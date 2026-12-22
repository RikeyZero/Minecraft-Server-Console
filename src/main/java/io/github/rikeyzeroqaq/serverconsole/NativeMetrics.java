package io.github.rikeyzeroqaq.serverconsole;

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.sun.jna.Structure.FieldOrder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Locale;

/** Samples CPU time and memory for a server process on Windows (JNA) or Linux (/proc). */
final class NativeMetrics {
    private static final boolean IS_WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    private static final boolean IS_LINUX =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux");
    // Linux USER_HZ is effectively always 100 on supported desktop/server kernels.
    private static final long LINUX_CLK_TCK = 100;

    private NativeMetrics() {
    }

    /** Returns a process sample, or {@code null} when the process cannot be read. */
    static ProcessSample sample(long pid) {
        if (IS_WINDOWS) {
            return sampleWindows(pid);
        }
        if (IS_LINUX) {
            return sampleLinux(pid);
        }
        return null;
    }

    private static ProcessSample sampleWindows(long pid) {
        Pointer handle = null;
        try {
            handle = Kernel32.INSTANCE.OpenProcess(0x0400 | 0x0010, false, (int) pid);
            if (handle == null) {
                return null;
            }
            ProcessMemoryCountersEx pmc = new ProcessMemoryCountersEx();
            pmc.cb = pmc.size();
            if (!Psapi.INSTANCE.GetProcessMemoryInfo(handle, pmc, pmc.cb)) {
                return null;
            }
            FileTime creation = new FileTime();
            FileTime exit = new FileTime();
            FileTime kernel = new FileTime();
            FileTime user = new FileTime();
            if (!Kernel32.INSTANCE.GetProcessTimes(handle, creation, exit, kernel, user)) {
                return null;
            }
            return new ProcessSample(pmc.WorkingSetSize, pmc.PrivateUsage,
                    kernel.toLong() + user.toLong());
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (handle != null) {
                try {
                    Kernel32.INSTANCE.CloseHandle(handle);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static ProcessSample sampleLinux(long pid) {
        try {
            Path proc = Paths.get("/proc", Long.toString(pid));
            String stat = Files.readString(proc.resolve("stat"));
            int close = stat.lastIndexOf(')');
            if (close < 0) {
                return null;
            }
            String[] fields = stat.substring(close + 2).trim().split("\\s+");
            // Fields after comm: state(0), ppid(1), ... utime(11), stime(12).
            if (fields.length < 13) {
                return null;
            }
            long ticks = Long.parseLong(fields[11]) + Long.parseLong(fields[12]);
            long cpu100ns = ticks * 10_000_000L / LINUX_CLK_TCK;
            long workingSet = -1;
            long privateBytes = -1;
            for (String line : Files.readAllLines(proc.resolve("status"))) {
                if (line.startsWith("VmRSS:")) {
                    workingSet = parseKb(line);
                } else if (line.startsWith("VmData:")) {
                    privateBytes = parseKb(line);
                }
            }
            if (workingSet < 0) {
                return null;
            }
            return new ProcessSample(workingSet, privateBytes, cpu100ns);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static long parseKb(String line) {
        String[] parts = line.trim().split("\\s+");
        if (parts.length < 2) {
            return -1;
        }
        try {
            return Long.parseLong(parts[1]) * 1024L;
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    record ProcessSample(long workingSet, long privateBytes, long cpu100ns) {
    }

    public interface Kernel32 extends Library {
        Kernel32 INSTANCE = Native.load("kernel32", Kernel32.class);

        Pointer OpenProcess(int desiredAccess, boolean inheritHandle, int processId);

        boolean CloseHandle(Pointer hObject);

        boolean GetProcessTimes(Pointer hProcess, FileTime creation, FileTime exit,
                                FileTime kernel, FileTime user);
    }

    public interface Psapi extends Library {
        Psapi INSTANCE = Native.load("psapi", Psapi.class);

        boolean GetProcessMemoryInfo(Pointer hProcess, ProcessMemoryCountersEx pmc, int cb);
    }

    @FieldOrder({"dwLowDateTime", "dwHighDateTime"})
    public static class FileTime extends Structure {
        public int dwLowDateTime;
        public int dwHighDateTime;

        public long toLong() {
            return (Integer.toUnsignedLong(dwHighDateTime) << 32)
                    | Integer.toUnsignedLong(dwLowDateTime);
        }
    }

    @FieldOrder({"cb", "PageFaultCount", "PeakWorkingSetSize", "WorkingSetSize",
            "QuotaPeakPagedPoolUsage", "QuotaPagedPoolUsage", "QuotaPeakNonPagedPoolUsage",
            "QuotaNonPagedPoolUsage", "PagefileUsage", "PeakPagefileUsage", "PrivateUsage"})
    public static class ProcessMemoryCountersEx extends Structure {
        public int cb;
        public int PageFaultCount;
        public long PeakWorkingSetSize;
        public long WorkingSetSize;
        public long QuotaPeakPagedPoolUsage;
        public long QuotaPagedPoolUsage;
        public long QuotaPeakNonPagedPoolUsage;
        public long QuotaNonPagedPoolUsage;
        public long PagefileUsage;
        public long PeakPagefileUsage;
        public long PrivateUsage;
    }
}
