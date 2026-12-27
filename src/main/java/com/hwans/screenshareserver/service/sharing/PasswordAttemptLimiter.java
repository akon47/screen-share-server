package com.hwans.screenshareserver.service.sharing;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Stops guessing the password of a channel: after {@link #MAX_FAILURES} wrong ones from the same
 * address, no more are looked at until {@link #WINDOW} has passed since the first of them.
 */
@Component
public class PasswordAttemptLimiter {
    static final int MAX_FAILURES = 10;
    static final Duration WINDOW = Duration.ofMinutes(5);

    private record Key(UUID channelId, String address) {
    }

    private record Failures(int count, Instant since) {
    }

    private final Map<Key, Failures> failures = new ConcurrentHashMap<>();
    private final Clock clock;

    public PasswordAttemptLimiter() {
        this(Clock.systemUTC());
    }

    PasswordAttemptLimiter(Clock clock) {
        this.clock = clock;
    }

    public boolean isBlocked(UUID channelId, String address) {
        var known = failures.get(new Key(channelId, address));
        return known != null && known.count() >= MAX_FAILURES && !isOver(known);
    }

    public void failed(UUID channelId, String address) {
        failures.values().removeIf(this::isOver);
        failures.merge(new Key(channelId, address), new Failures(1, clock.instant()),
                (known, first) -> new Failures(known.count() + 1, known.since()));
    }

    private boolean isOver(Failures known) {
        return clock.instant().isAfter(known.since().plus(WINDOW));
    }
}
