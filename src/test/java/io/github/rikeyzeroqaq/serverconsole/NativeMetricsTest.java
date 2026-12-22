package io.github.rikeyzeroqaq.serverconsole;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NativeMetricsTest {
    @Test
    @EnabledOnOs({OS.WINDOWS, OS.LINUX})
    void samplesCurrentProcess() {
        NativeMetrics.ProcessSample sample = NativeMetrics.sample(ProcessHandle.current().pid());

        assertNotNull(sample);
        assertTrue(sample.workingSet() > 0);
        assertTrue(sample.cpu100ns() >= 0);
    }
}
