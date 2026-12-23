package com.medassist.service;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/**
 * Fast, deterministic tests for {@link ActivityMonitor}.
 * Verifies zero randomness and exact sleep/waking hour boundaries.
 */
class ActivityMonitorTest {

    @Test
    void testWakingHoursReturnActive() {
        for (int hour = 6; hour < 22; hour++) {
            assertTrue(ActivityMonitor.deterministicFallback(hour),
                    "Hour " + hour + " should be active");
            assertFalse(ActivityMonitor.isSleepHour(hour));
        }
    }

    @Test
    void testSleepHoursReturnInactive() {
        int[] sleepHours = {22, 23, 0, 1, 2, 3, 4, 5};
        for (int hour : sleepHours) {
            assertFalse(ActivityMonitor.deterministicFallback(hour),
                    "Hour " + hour + " should be inactive");
            assertTrue(ActivityMonitor.isSleepHour(hour));
        }
    }

    @Test
    void testFallbackIsStrictlyDeterministic() {
        for (int hour = 0; hour < 24; hour++) {
            boolean first = ActivityMonitor.deterministicFallback(hour);
            boolean second = ActivityMonitor.deterministicFallback(hour);
            assertEquals(first, second, "Hour " + hour + " must be deterministic");
        }
    }
}
