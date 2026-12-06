package com.tio.serverjanitor.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import org.slf4j.Marker;
import org.slf4j.event.Level;
import org.slf4j.helpers.AbstractLogger;
import org.slf4j.helpers.MessageFormatter;

final class SafeExecutionTest {

    @Test
    void swallowsExceptionsAndReturnsFallback() {
        RecordingLogger logger = new RecordingLogger();
        SafeExecution safe = new SafeExecution(() -> 1_000L, logger, 10_000L);

        assertTrue(safe.run("ok_task", () -> {}));
        assertFalse(safe.run("failing_task", () -> {
            throw new IllegalStateException("boom");
        }));
        assertEquals("fallback", safe.call("failing_call", () -> {
            throw new RuntimeException("boom2");
        }, "fallback"));
        assertEquals("ok", safe.call("ok_call", () -> "ok", "fallback"));
        assertEquals(2, logger.errorMessages.size());
    }

    @Test
    void rateLimitsRepeatedFailuresPerTaskAndReportsSuppressedCount() {
        AtomicLong clock = new AtomicLong(1_000L);
        RecordingLogger logger = new RecordingLogger();
        SafeExecution safe = new SafeExecution(clock::get, logger, 5_000L);

        // First failure logs immediately
        safe.run("tick_scan", () -> {
            throw new IllegalStateException("fail1");
        });
        assertEquals(1, logger.errorMessages.size());

        // Failures within 5_000 ms window are suppressed
        clock.set(2_000L);
        safe.run("tick_scan", () -> {
            throw new IllegalStateException("fail2");
        });
        clock.set(4_999L);
        safe.run("tick_scan", () -> {
            throw new IllegalStateException("fail3");
        });
        assertEquals(1, logger.errorMessages.size());

        // Different task name has independent rate-limit bucket
        safe.run("other_task", () -> {
            throw new IllegalStateException("other");
        });
        assertEquals(2, logger.errorMessages.size());

        // Window expires at 6_000 ms -> logs and reports 2 suppressed failures
        clock.set(6_000L);
        safe.run("tick_scan", () -> {
            throw new IllegalStateException("fail4");
        });
        assertEquals(3, logger.errorMessages.size());
        assertTrue(logger.errorMessages.get(2).contains("2 similar failures suppressed"));
    }

    @Test
    void clearRateLimitStateAllowsImmediateLogAgain() {
        AtomicLong clock = new AtomicLong(1_000L);
        RecordingLogger logger = new RecordingLogger();
        SafeExecution safe = new SafeExecution(clock::get, logger, 10_000L);

        safe.run("task", () -> {
            throw new RuntimeException("first");
        });
        safe.clearRateLimitState();
        clock.set(1_100L);
        safe.run("task", () -> {
            throw new RuntimeException("second");
        });

        assertEquals(2, logger.errorMessages.size());
    }

    private static final class RecordingLogger extends AbstractLogger {
        private static final long serialVersionUID = 1L;
        private final transient List<String> errorMessages = new ArrayList<>();

        @Override
        public boolean isTraceEnabled() {
            return false;
        }

        @Override
        public boolean isTraceEnabled(Marker marker) {
            return false;
        }

        @Override
        public boolean isDebugEnabled() {
            return false;
        }

        @Override
        public boolean isDebugEnabled(Marker marker) {
            return false;
        }

        @Override
        public boolean isInfoEnabled() {
            return false;
        }

        @Override
        public boolean isInfoEnabled(Marker marker) {
            return false;
        }

        @Override
        public boolean isWarnEnabled() {
            return false;
        }

        @Override
        public boolean isWarnEnabled(Marker marker) {
            return false;
        }

        @Override
        public boolean isErrorEnabled() {
            return true;
        }

        @Override
        public boolean isErrorEnabled(Marker marker) {
            return true;
        }

        @Override
        protected String getFullyQualifiedCallerName() {
            return null;
        }

        @Override
        protected void handleNormalizedLoggingCall(
                Level level,
                Marker marker,
                String messagePattern,
                Object[] arguments,
                Throwable throwable) {
            if (level == Level.ERROR) {
                errorMessages.add(MessageFormatter.arrayFormat(messagePattern, arguments).getMessage());
            }
        }
    }
}
