package com.hwans.screenshareserver.service.sharing;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PasswordAttemptLimiterTest {
    private Instant now = Instant.parse("2026-01-01T00:00:00Z");
    private final PasswordAttemptLimiter limiter = new PasswordAttemptLimiter(new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    });
    private final UUID channelId = UUID.randomUUID();

    private void fail(int times) {
        for (int i = 0; i < times; i++) {
            limiter.failed(channelId, "a");
        }
    }

    @Test
    void blocksAfterTooManyFailuresAndOnlyThatAddressAndChannel() {
        fail(PasswordAttemptLimiter.MAX_FAILURES - 1);
        assertFalse(limiter.isBlocked(channelId, "a"));
        fail(1);
        assertTrue(limiter.isBlocked(channelId, "a"));
        assertFalse(limiter.isBlocked(channelId, "b"));
        assertFalse(limiter.isBlocked(UUID.randomUUID(), "a"));
    }

    @Test
    void letsTryAgainLater() {
        fail(PasswordAttemptLimiter.MAX_FAILURES);
        now = now.plus(PasswordAttemptLimiter.WINDOW);
        assertTrue(limiter.isBlocked(channelId, "a"));
        now = now.plus(Duration.ofSeconds(1));
        assertFalse(limiter.isBlocked(channelId, "a"));
        fail(1);
        assertFalse(limiter.isBlocked(channelId, "a"), "counting starts over");
    }
}
