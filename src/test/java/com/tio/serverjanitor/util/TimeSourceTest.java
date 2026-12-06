package com.tio.serverjanitor.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

final class TimeSourceTest {

    @Test
    void clampDeltaHandlesNegativeZeroNormalAndOverMax() {
        assertEquals(0L, TimeSource.clampDelta(-50L, 1_000L));
        assertEquals(0L, TimeSource.clampDelta(0L, 1_000L));
        assertEquals(50L, TimeSource.clampDelta(50L, 1_000L));
        assertEquals(1_000L, TimeSource.clampDelta(1_000L, 1_000L));
        assertEquals(1_000L, TimeSource.clampDelta(600_000L, 1_000L));
        assertEquals(0L, TimeSource.clampDelta(100L, 0L));
    }

    @Test
    void clampDeltaRejectsNegativeMax() {
        assertThrows(IllegalArgumentException.class, () -> TimeSource.clampDelta(10L, -1L));
    }

    @Test
    void clampTickDeltaClampsLargePauseGapsToDefaultMax() {
        assertEquals(50L, TimeSource.clampTickDelta(1_000L, 1_050L));
        assertEquals(TimeSource.DEFAULT_MAX_TICK_DELTA_MS, TimeSource.clampTickDelta(1_000L, 900_000L));
        assertEquals(0L, TimeSource.clampTickDelta(2_000L, 1_500L));
    }
}
