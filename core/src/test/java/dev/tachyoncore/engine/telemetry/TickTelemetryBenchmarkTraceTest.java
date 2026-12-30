package dev.tachyoncore.engine.telemetry;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class TickTelemetryBenchmarkTraceTest {
    @Test
    void returnsChronologicalLast256SamplesAndResetDetachesTrace() {
        TickTelemetry telemetry = TickTelemetry.get();
        telemetry.resetForTest();
        try {
            for (int i = 1; i <= 300; i++) {
                telemetry.recordTickNanos(i);
            }
            long[] expected = new long[256];
            for (int i = 0; i < expected.length; i++) {
                expected[i] = i + 45;
            }
            long[] raw = telemetry.copyRecentTickNanosForTest();
            assertArrayEquals(expected, raw);
            assertEquals(173.0 / 1_000_000.0, telemetry.snapshot().p50Mspt(), 1e-12);
            telemetry.resetForTest();
            assertArrayEquals(new long[0], telemetry.copyRecentTickNanosForTest());
            assertArrayEquals(expected, raw);
        } finally {
            telemetry.resetForTest();
        }
    }
}
