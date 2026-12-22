package io.github.rikeyzeroqaq.serverconsole;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exercises the coordinator with a real child process and real stdin/stdout pipes. */
class ShutdownCoordinatorProcessTest {
    private static final String READY_LINE = "[12:00:00] [Server thread/INFO]: Done (0.100s)! For help, type \"help\"";

    @Test
    void closeDuringDelayedStartupSendsStopOnlyAfterObservedReadyAndExitsWithoutForce() throws Exception {
        Process process = startFake("--ready-delay-ms", "700");
        assertEquals(process.pid(), ServerProcesses.findServerPid(process.toHandle()));
        BufferedWriter stdin = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
        AtomicBoolean readySeenByReader = new AtomicBoolean();
        AtomicBoolean stopSentBeforeReady = new AtomicBoolean();
        AtomicInteger stopWrites = new AtomicInteger();
        AtomicInteger forceCalls = new AtomicInteger();
        AtomicReference<ShutdownCoordinator.ShutdownResult> result = new AtomicReference<>();
        CountDownLatch stopped = new CountDownLatch(1);

        ShutdownCoordinator[] holder = new ShutdownCoordinator[1];
        ShutdownCoordinator.Effects effects = new ShutdownCoordinator.Effects() {
            @Override
            public boolean sendStop() {
                if (!readySeenByReader.get()) {
                    stopSentBeforeReady.set(true);
                }
                stopWrites.incrementAndGet();
                synchronized (stdin) {
                    try {
                        stdin.write("stop");
                        stdin.newLine();
                        stdin.flush();
                        return true;
                    } catch (Exception e) {
                        return false;
                    }
                }
            }

            @Override
            public ServerProcesses.TerminationResult forceTerminate() {
                forceCalls.incrementAndGet();
                return ServerProcesses.killTree(process.toHandle());
            }

            @Override
            public boolean isTreeAlive() {
                return process.isAlive();
            }
        };
        ShutdownCoordinator coordinator = new ShutdownCoordinator(
                ServerLogEvents.defaults(), ShutdownCoordinator.Timings.DEFAULT, System::nanoTime,
                effects, new ShutdownCoordinator.Listener() {
                    @Override
                    public void onStopped(ShutdownCoordinator.ShutdownResult value) {
                        result.set(value);
                        stopped.countDown();
                    }
                });
        holder[0] = coordinator;

        Thread outputReader = new Thread(() -> {
            try (BufferedReader out = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = out.readLine()) != null) {
                    if (line.contains("Done (")) {
                        readySeenByReader.set(true);
                    }
                    coordinator.onLogLine(line);
                }
            } catch (Exception ignored) {
            }
        }, "fake-server-output-reader");
        outputReader.setDaemon(true);
        outputReader.start();

        ScheduledExecutorService ticker = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "fake-server-shutdown-ticker");
            t.setDaemon(true);
            return t;
        });
        try {
            ticker.scheduleAtFixedRate(coordinator::tick, 20, 20, TimeUnit.MILLISECONDS);
            process.onExit().thenRun(coordinator::onProcessExited);

            coordinator.onCloseRequested();
            assertTrue(coordinator.getState() == ShutdownCoordinator.State.WAITING_FOR_READY
                            || coordinator.getState() == ShutdownCoordinator.State.RUNNING
                            || coordinator.getState() == ShutdownCoordinator.State.STOP_REQUESTED,
                    "close during startup must wait, or already be past ready if startup was fast");

            assertTrue(stopped.await(15, TimeUnit.SECONDS), "fake server should stop promptly after readiness");
            assertNotNull(result.get());
            assertEquals(ShutdownCoordinator.Outcome.GRACEFUL_STOP, result.get().outcome());
            assertEquals(0, forceCalls.get(), "natural exit must not be forced");
            assertEquals(1, stopWrites.get(), "stop should be written exactly once");
            assertFalse(stopSentBeforeReady.get(), "stop must never be sent before the ready line is observed");
            assertTrue(readySeenByReader.get(), "the fake server must have reported readiness");
            assertTrue(process.waitFor(5, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
            assertEquals(ShutdownCoordinator.State.STOPPED, coordinator.getState());
        } finally {
            ticker.shutdownNow();
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
            }
            outputReader.join(3000);
            stdin.close();
        }
    }

    @Test
    void realProcessThatIgnoresStopIsLeftAliveAtTimeoutUntilUserDecides() throws Exception {
        Process process = startFake("--ignore-stop", "--ready-delay-ms", "100");
        BufferedWriter stdin = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
        AtomicBoolean readySeen = new AtomicBoolean();
        AtomicInteger forceCalls = new AtomicInteger();
        AtomicInteger stopWrites = new AtomicInteger();
        CountDownLatch ready = new CountDownLatch(1);
        CountDownLatch stalled = new CountDownLatch(1);
        AtomicBoolean stopped = new AtomicBoolean();

        ShutdownCoordinator.Effects effects = new ShutdownCoordinator.Effects() {
            @Override
            public boolean sendStop() {
                stopWrites.incrementAndGet();
                synchronized (stdin) {
                    try {
                        stdin.write("stop");
                        stdin.newLine();
                        stdin.flush();
                        return true;
                    } catch (Exception e) {
                        return false;
                    }
                }
            }

            @Override
            public ServerProcesses.TerminationResult forceTerminate() {
                forceCalls.incrementAndGet();
                return ServerProcesses.killTree(process.toHandle());
            }

            @Override
            public boolean isTreeAlive() {
                return process.isAlive();
            }
        };
        ShutdownCoordinator.Timings fast = new ShutdownCoordinator.Timings(
                Duration.ofSeconds(2), Duration.ofMillis(250), Duration.ofMillis(500), Duration.ofMillis(300));
        ShutdownCoordinator coordinator = new ShutdownCoordinator(
                ServerLogEvents.defaults(), fast, System::nanoTime, effects,
                new ShutdownCoordinator.Listener() {
                    @Override
                    public void onStateChanged(ShutdownCoordinator.State previous, ShutdownCoordinator.State current) {
                        if (current == ShutdownCoordinator.State.RUNNING) {
                            ready.countDown();
                        }
                        if (current == ShutdownCoordinator.State.STALLED) {
                            stalled.countDown();
                        }
                    }

                    @Override
                    public void onStopped(ShutdownCoordinator.ShutdownResult result) {
                        stopped.set(true);
                    }
                });

        Thread outputReader = new Thread(() -> {
            try (BufferedReader out = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = out.readLine()) != null) {
                    if (line.contains("Done (")) {
                        readySeen.set(true);
                    }
                    coordinator.onLogLine(line);
                }
            } catch (Exception ignored) {
            }
        }, "fake-server-ignore-stop-reader");
        outputReader.setDaemon(true);
        outputReader.start();

        ScheduledExecutorService ticker = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "fake-server-ignore-stop-ticker");
            t.setDaemon(true);
            return t;
        });
        try {
            process.onExit().thenRun(coordinator::onProcessExited);
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            assertTrue(readySeen.get());
            ticker.scheduleAtFixedRate(coordinator::tick, 20, 20, TimeUnit.MILLISECONDS);

            coordinator.onCloseRequested();
            assertTrue(stalled.await(8, TimeUnit.SECONDS), "ignored stop should eventually stall");

            assertEquals(ShutdownCoordinator.State.STALLED, coordinator.getState());
            assertEquals(ShutdownCoordinator.StallReason.STOP_NOT_ACKNOWLEDGED, coordinator.getStallReason());
            assertEquals(1, stopWrites.get());
            assertEquals(0, forceCalls.get(), "timeout must not force-terminate a process without save confirmation");
            assertFalse(stopped.get(), "process must still be alive while waiting for the user's decision");
            assertTrue(process.isAlive());
        } finally {
            ticker.shutdownNow();
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
            }
            coordinator.onProcessExited();
            outputReader.join(3000);
            stdin.close();
        }
    }

    @Test
    void forceTerminationWaitsUntilTheChildProcessIsReallyGone() throws Exception {
        Process process = startFake("--ignore-stop", "--ready-delay-ms", "5000");
        try {
            assertTrue(process.isAlive());
            ServerProcesses.TerminationResult result = ServerProcesses.killTree(process.toHandle());

            assertTrue(result.allExited());
            assertTrue(result.survivingPids().isEmpty());
            assertFalse(process.isAlive());
            assertTrue(process.waitFor(5, TimeUnit.SECONDS));
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                process.waitFor(5, TimeUnit.SECONDS);
            }
        }
    }

    private static Process startFake(String... extraArgs) throws Exception {
        Path javaExecutable = Paths.get(System.getProperty("java.home"), "bin",
                System.getProperty("os.name", "").toLowerCase().contains("win") ? "java.exe" : "java");
        Path testClasses = Paths.get(FakeMinecraftServer.class.getProtectionDomain()
                .getCodeSource().getLocation().toURI());
        List<String> command = new java.util.ArrayList<>(List.of(
                javaExecutable.toString(), "-cp", testClasses.toString(), FakeMinecraftServer.class.getName()));
        command.addAll(List.of(extraArgs));
        return new ProcessBuilder(command).redirectErrorStream(true).start();
    }
}
