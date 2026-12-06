package com.tio.serverjanitor.util;

import net.minecraft.Util;

/**
 * Injectable monotonic millisecond clock used by schedulers, cooldowns, and rate limiters.
 *
 * <p>Provides delta clamping so Singleplayer pauses do not trigger timer or warning bursts on resume.
 */
@FunctionalInterface
public interface TimeSource {
    long DEFAULT_MAX_TICK_DELTA_MS = 1_000L;

    TimeSource SYSTEM = Util::getMillis;

    /**
     * @return current monotonic timestamp in milliseconds
     */
    long millis();

    /**
     * Clamps an elapsed delta to {@code [0, maxDeltaMillis]}.
     *
     * @param rawDeltaMillis raw elapsed milliseconds
     * @param maxDeltaMillis maximum allowed delta per step (must be {@code >= 0})
     * @return clamped delta in milliseconds
     */
    static long clampDelta(long rawDeltaMillis, long maxDeltaMillis) {
        if (maxDeltaMillis < 0L) {
            throw new IllegalArgumentException("maxDeltaMillis must be >= 0, got " + maxDeltaMillis);
        }
        if (rawDeltaMillis <= 0L) {
            return 0L;
        }
        return Math.min(rawDeltaMillis, maxDeltaMillis);
    }

    /**
     * Computes a tick delta clamped to {@link #DEFAULT_MAX_TICK_DELTA_MS}.
     *
     * @param previousMillis previous tick timestamp in milliseconds
     * @param currentMillis current tick timestamp in milliseconds
     * @return clamped tick delta in milliseconds
     */
    static long clampTickDelta(long previousMillis, long currentMillis) {
        return clampDelta(currentMillis - previousMillis, DEFAULT_MAX_TICK_DELTA_MS);
    }
}
