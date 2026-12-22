package io.github.rikeyzeroqaq.serverconsole;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

/** Helpers for locating and terminating the Java process tree of one launched server. */
public final class ServerProcesses {
    private static final Duration DEFAULT_KILL_TIMEOUT = Duration.ofSeconds(3);

    private ServerProcesses() {
    }

    /** Result of a force-termination attempt. */
    public record TerminationResult(boolean allExited, List<Long> survivingPids) {
        public TerminationResult {
            survivingPids = List.copyOf(survivingPids);
        }

        public static TerminationResult success() {
            return new TerminationResult(true, List.of());
        }
    }

    /** Finds the deepest live Java descendant of this GUI process. */
    public static long findServerPid() {
        return findServerPid(ProcessHandle.current());
    }

    /**
     * Finds the deepest live Java descendant of {@code root}. Unlike scanning this GUI's process
     * tree, this cannot accidentally pick a Java process launched outside this server session.
     */
    public static long findServerPid(ProcessHandle root) {
        if (root == null) {
            return -1;
        }
        long bestPid = -1;
        int bestDepth = -1;
        if (root.isAlive()) {
            String rootCommand = root.info().command().orElse("").toLowerCase(Locale.ROOT);
            String rootCommandLine = root.info().commandLine().orElse("").toLowerCase(Locale.ROOT);
            if (isJavaCommand(rootCommand, rootCommandLine)) {
                // run.sh may use "exec java", replacing the shell so the server itself is the root.
                bestPid = root.pid();
                bestDepth = -1;
            }
        }
        try (Stream<ProcessHandle> descendants = root.descendants()) {
            Iterable<ProcessHandle> it = descendants::iterator;
            for (ProcessHandle ph : it) {
                if (!ph.isAlive()) {
                    continue;
                }
                String command = ph.info().command().orElse("").toLowerCase(Locale.ROOT);
                String commandLine = ph.info().commandLine().orElse("").toLowerCase(Locale.ROOT);
                if (!isJavaCommand(command, commandLine)) {
                    continue;
                }
                int depth = 0;
                ProcessHandle p = ph;
                while (p.parent().isPresent() && !p.parent().get().equals(root) && depth < 20) {
                    depth++;
                    p = p.parent().get();
                }
                if (depth > bestDepth) {
                    bestDepth = depth;
                    bestPid = ph.pid();
                }
            }
        } catch (Exception ignored) {
        }
        return bestPid;
    }

    static boolean isJavaCommand(String command, String commandLine) {
        String normalized = command.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        String name = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        if (name.equals("java") || name.equals("java.exe") || name.equals("javaw.exe")) {
            return true;
        }
        for (String token : commandLine.split("\\s+")) {
            String t = token.replace("\"", "").replace('\\', '/');
            int i = t.lastIndexOf('/');
            if (i >= 0) {
                t = t.substring(i + 1);
            }
            if (t.equals("java") || t.equals("java.exe") || t.equals("javaw.exe")) {
                return true;
            }
        }
        return false;
    }

    /** Forcefully terminates the launch process, its current descendants and any tracked child. */
    public static TerminationResult killTree(ProcessHandle root, ProcessHandle... additionalHandles) {
        return killTree(root, DEFAULT_KILL_TIMEOUT, additionalHandles);
    }

    /**
     * Sends a forced-termination request to children first, then their parents, and waits for the
     * processes to disappear. Returns {@code allExited=false} with surviving PIDs on timeout.
     */
    public static TerminationResult killTree(ProcessHandle root, Duration timeout,
                                             ProcessHandle... additionalHandles) {
        Map<Long, ProcessHandle> targets = new LinkedHashMap<>();
        List<ProcessHandle> roots = new ArrayList<>();
        if (root != null) {
            roots.add(root);
        }
        if (additionalHandles != null) {
            for (ProcessHandle extra : additionalHandles) {
                if (extra != null) {
                    roots.add(extra);
                }
            }
        }
        for (ProcessHandle base : roots) {
            if (base.isAlive()) {
                targets.put(base.pid(), base);
            }
            try (Stream<ProcessHandle> descendants = base.descendants()) {
                descendants.filter(ProcessHandle::isAlive)
                        .forEach(ph -> targets.putIfAbsent(ph.pid(), ph));
            } catch (Exception ignored) {
            }
        }
        if (targets.isEmpty()) {
            return TerminationResult.success();
        }

        List<ProcessHandle> ordered = new ArrayList<>(targets.values());
        ordered.sort(Comparator.comparingInt(ServerProcesses::depthFromRoot).reversed()
                .thenComparingLong(ProcessHandle::pid));
        for (ProcessHandle ph : ordered) {
            try {
                if (ph.isAlive()) {
                    ph.destroyForcibly();
                }
            } catch (Exception ignored) {
            }
        }

        long timeoutNanos = Math.max(0L, timeout == null ? 0L : timeout.toNanos());
        long deadline = System.nanoTime() + timeoutNanos;
        boolean interrupted = false;
        while (true) {
            List<Long> surviving = new ArrayList<>();
            for (ProcessHandle ph : ordered) {
                if (ph.isAlive()) {
                    surviving.add(ph.pid());
                }
            }
            if (surviving.isEmpty()) {
                return TerminationResult.success();
            }
            if (System.nanoTime() >= deadline || interrupted) {
                surviving.sort(Long::compareTo);
                return new TerminationResult(false, surviving);
            }
            try {
                Thread.sleep(Math.min(50L, Math.max(1L, (deadline - System.nanoTime()) / 1_000_000L)));
            } catch (InterruptedException e) {
                interrupted = true;
                Thread.currentThread().interrupt();
            }
        }
    }

    private static int depthFromRoot(ProcessHandle handle) {
        int depth = 0;
        ProcessHandle current = handle;
        while (current.parent().isPresent() && depth < 100) {
            depth++;
            current = current.parent().get();
        }
        return depth;
    }
}
