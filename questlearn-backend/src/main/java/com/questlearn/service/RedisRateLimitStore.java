package com.questlearn.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * The counters kept in Redis, so every backend instance sees one window per action
 * and address instead of its own copy.
 *
 * <p>Each bucket is a sorted set of request times, scored with the Redis clock (not
 * the caller's, which can differ between machines). The whole check runs as one Lua
 * script, so two instances cannot both read "19 used" and both allow the 20th call:
 * Redis runs scripts one at a time. A key holds at most {@code limit} members and
 * expires a window after its last request, so the set of keys cleans itself up.</p>
 *
 * <p>When Redis cannot answer, the request is counted in this instance's own window
 * instead of being refused or allowed without a check, and a warning says so. That
 * keeps sign-up working during a Redis restart; the cost is that the limits are
 * per instance again until Redis answers.</p>
 */
@Slf4j
public class RedisRateLimitStore implements RateLimitStore {

    /**
     * ARGV[1] window in ms, ARGV[2] limit, ARGV[3] unique member for this hit.
     * Returns 1 when the hit was counted, 0 when the bucket is full.
     */
    private static final RedisScript<Long> SLIDING_WINDOW = new DefaultRedisScript<>("""
            local key = KEYS[1]
            local window = tonumber(ARGV[1])
            local limit = tonumber(ARGV[2])
            local now = redis.call('TIME')
            local now_ms = tonumber(now[1]) * 1000 + math.floor(tonumber(now[2]) / 1000)
            redis.call('ZREMRANGEBYSCORE', key, '-inf', now_ms - window)
            if redis.call('ZCARD', key) >= limit then
                redis.call('PEXPIRE', key, window)
                return 0
            end
            redis.call('ZADD', key, now_ms, ARGV[3])
            redis.call('PEXPIRE', key, window)
            return 1
            """, Long.class);

    private static final long WARN_INTERVAL_NANOS = TimeUnit.MINUTES.toNanos(1);

    private final StringRedisTemplate redis;
    private final String keyPrefix;
    private final RateLimitStore localWindow;

    private volatile long lastWarningAt;

    /**
     * @param localWindow the store that counts while Redis cannot answer, normally
     *                    this instance's {@link InMemoryRateLimitStore}
     */
    public RedisRateLimitStore(StringRedisTemplate redis, String keyPrefix, RateLimitStore localWindow) {
        this.redis = redis;
        this.keyPrefix = keyPrefix == null ? "" : keyPrefix;
        this.localWindow = localWindow;
    }

    @Override
    public boolean recordIfAllowed(String bucket, String address, Duration window, int limit) {
        try {
            // Every argument must be a String: StringRedisTemplate serialises them with
            // the String serializer, which casts, so a Long here fails at runtime.
            Long counted = redis.execute(SLIDING_WINDOW,
                    List.of(keyPrefix + bucket + '|' + address),
                    Long.toString(window.toMillis()),
                    Integer.toString(limit),
                    UUID.randomUUID().toString());
            if (counted != null) {
                return counted == 1L;
            }
            warnFallback("no reply");
        } catch (DataAccessException ex) {
            warnFallback(ex.getMessage());
        }
        return localWindow.recordIfAllowed(bucket, address, window, limit);
    }

    /** Not tracked here: the buckets live in Redis and expire on their own. */
    @Override
    public int trackedBuckets() {
        return -1;
    }

    private void warnFallback(String reason) {
        long now = System.nanoTime();
        if (now - lastWarningAt < WARN_INTERVAL_NANOS) {
            return;
        }
        lastWarningAt = now;
        log.warn("Redis did not count a rate-limit hit ({}). Using this instance's own window "
                + "until it answers again.", reason);
    }
}
