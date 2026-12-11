package com.alergoassist.identity.infrastructure.adapter.in.rest;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

public final class AuthenticationRateLimit {
    private record Bucket(Instant resetsAt, int requests) {}

    private final int requests;
    private final int clients;
    private final Duration window;
    private final Clock clock;
    private final Map<String, Bucket> buckets = new HashMap<>();

    public AuthenticationRateLimit(int requests, int clients, Duration window, Clock clock) {
        this.requests = requests;
        this.clients = clients;
        this.window = window;
        this.clock = clock;
    }

    public synchronized long retryAfter(String address) {
        Instant now = clock.instant();
        Bucket bucket = buckets.get(address);
        if (bucket != null && now.isBefore(bucket.resetsAt())) {
            if (bucket.requests() >= requests) {
                Duration remaining = Duration.between(now, bucket.resetsAt());
                return remaining.toSeconds() + (remaining.toNanosPart() == 0 ? 0 : 1);
            }
            buckets.put(address, new Bucket(bucket.resetsAt(), bucket.requests() + 1));
            return 0;
        }

        if (buckets.size() >= clients && bucket == null) {
            buckets.values().removeIf(value -> !now.isBefore(value.resetsAt()));
            if (buckets.size() >= clients) {
                return window.toSeconds();
            }
        }
        buckets.put(address, new Bucket(now.plus(window), 1));
        return 0;
    }
}
