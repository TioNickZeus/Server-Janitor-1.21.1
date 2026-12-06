package com.tio.serverjanitor.util;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import org.slf4j.Logger;

import com.tio.serverjanitor.ServerJanitor;

/**
 * Instance-scoped exception guard for tick loops and event handlers with rate-limited error logging.
 *
 * <p>Prevents any internal failure from crashing the server tick thread or flooding logs at 20 TPS.
 */
public final class SafeExecution {
    public static final long DEFAULT_RATE_LIMIT_MILLIS = 10_000L;

    private final TimeSource timeSource;
    private final Logger logger;
    private final long rateLimitMillis;
    private final ConcurrentHashMap<String, FailureBucket> buckets = new ConcurrentHashMap<>();

    public SafeExecution(TimeSource timeSource) {
        this(timeSource, ServerJanitor.LOGGER, DEFAULT_RATE_LIMIT_MILLIS);
    }

    public SafeExecution(TimeSource timeSource, Logger logger, long rateLimitMillis) {
        this.timeSource = Objects.requireNonNull(timeSource, "timeSource");
        this.logger = Objects.requireNonNull(logger, "logger");
        if (rateLimitMillis < 0L) {
            throw new IllegalArgumentException("rateLimitMillis must be >= 0, got " + rateLimitMillis);
        }
        this.rateLimitMillis = rateLimitMillis;
    }

    /**
     * Executes {@code action} and catches any {@link Exception}, logging failures at most once per
     * {@code rateLimitMillis} window for the same {@code taskName}.
     *
     * @return {@code true} if {@code action} completed normally, {@code false} if an exception was caught
     */
    public boolean run(String taskName, Runnable action) {
        Objects.requireNonNull(action, "action");
        try {
            action.run();
            return true;
        } catch (Exception ex) {
            logFailure(taskName, ex);
            return false;
        }
    }

    /**
     * Evaluates {@code action} and returns {@code fallback} if an {@link Exception} is thrown.
     */
    public <T> T call(String taskName, Supplier<T> action, T fallback) {
        Objects.requireNonNull(action, "action");
        try {
            return action.get();
        } catch (Exception ex) {
            logFailure(taskName, ex);
            return fallback;
        }
    }

    /**
     * Clears accumulated per-task rate-limit state (e.g. on server shutdown).
     */
    public void clearRateLimitState() {
        buckets.clear();
    }

    private void logFailure(String rawTaskName, Exception ex) {
        String taskName = normalizeTaskName(rawTaskName);
        long now = timeSource.millis();
        FailureBucket bucket = buckets.computeIfAbsent(taskName, ignored -> new FailureBucket());

        boolean shouldLog;
        long suppressedSinceLastLog = 0L;
        synchronized (bucket) {
            if (!bucket.hasLogged || (now - bucket.lastLogMillis) >= rateLimitMillis) {
                shouldLog = true;
                suppressedSinceLastLog = bucket.suppressedCount;
                bucket.hasLogged = true;
                bucket.lastLogMillis = now;
                bucket.suppressedCount = 0L;
            } else {
                shouldLog = false;
                bucket.suppressedCount++;
            }
        }

        if (shouldLog) {
            if (suppressedSinceLastLog > 0L) {
                logger.error(
                        "[ServerJanitor] Unhandled exception in '{}' ({} similar failures suppressed)",
                        taskName,
                        suppressedSinceLastLog,
                        ex);
            } else {
                logger.error("[ServerJanitor] Unhandled exception in '{}'", taskName, ex);
            }
        }
    }

    private static String normalizeTaskName(String taskName) {
        if (taskName == null || taskName.isBlank()) {
            return "unnamed";
        }
        return taskName.trim();
    }

    private static final class FailureBucket {
        private boolean hasLogged;
        private long lastLogMillis;
        private long suppressedCount;
    }
}
