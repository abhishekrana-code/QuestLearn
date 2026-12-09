package com.questlearn.service;

import java.time.Duration;

/**
 * Where the per-client-address counters live. Two implementations: one keeps them in
 * this process, the other in Redis so every backend instance counts the same window.
 *
 * <p>A store only counts. The ceilings, the refusal text and the order of the checks
 * stay in {@link IpRateLimiter}, so switching stores cannot change a limit.</p>
 */
public interface RateLimitStore {

    /**
     * Counts one request against a bucket and says whether it fits.
     *
     * <p>Hits older than {@code window} are forgotten first, a bucket already at
     * {@code limit} refuses without recording the hit (so a refused caller does not
     * extend its own window), and anything else records the hit and is allowed.</p>
     *
     * @param bucket  the action name, so each action keeps its own budget
     * @param address the client address, already normalised by the limiter
     */
    boolean recordIfAllowed(String bucket, String address, Duration window, int limit);

    /** Buckets held locally now; for tests. -1 when the store keeps no local table. */
    int trackedBuckets();
}
