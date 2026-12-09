package com.questlearn.service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The counters kept in this process: a rolling window of instants per action and
 * address. Correct for one instance; a second instance keeps its own copy, which is
 * why {@link RedisRateLimitStore} exists.
 */
public class InMemoryRateLimitStore implements RateLimitStore {

    private final int maxTrackedBuckets;

    /**
     * Ordered by last use, so the head is the bucket that has gone longest without
     * a request. That order is the whole of the bound; see {@link #dropOldestBuckets()}.
     */
    private final LinkedHashMap<String, Deque<Instant>> hits =
            new LinkedHashMap<>(16, 0.75f, true);

    public InMemoryRateLimitStore(int maxTrackedBuckets) {
        this.maxTrackedBuckets = Math.max(1, maxTrackedBuckets);
    }

    @Override
    public boolean recordIfAllowed(String bucket, String address, Duration window, int limit) {
        Instant now = Instant.now();
        Instant cutoff = now.minus(window);
        String key = bucket + '|' + address;
        synchronized (hits) {
            Deque<Instant> recent = hits.get(key);
            if (recent == null) {
                recent = new ArrayDeque<>();
                hits.put(key, recent);
                dropOldestBuckets();
            }
            while (!recent.isEmpty() && recent.peekFirst().isBefore(cutoff)) {
                recent.pollFirst();
            }
            if (recent.size() >= limit) {
                return false;
            }
            recent.addLast(now);
            return true;
        }
    }

    /**
     * Keeps the map inside its bound by dropping the bucket that has gone longest
     * without a request, until the size is back under the ceiling. This never turns
     * a newcomer away: a new bucket takes the place of the oldest one instead of
     * being refused. It also cannot drop a bucket that is still in use, because each
     * request moves its own bucket to the most-recently-used end. The trade-off is
     * that a flood of fresh addresses can drop an old bucket and so restart that
     * address's budget before its window ends.
     */
    private void dropOldestBuckets() {
        Iterator<Map.Entry<String, Deque<Instant>>> oldestFirst = hits.entrySet().iterator();
        while (hits.size() > maxTrackedBuckets && oldestFirst.hasNext()) {
            oldestFirst.next();
            oldestFirst.remove();
        }
    }

    @Override
    public int trackedBuckets() {
        synchronized (hits) {
            return hits.size();
        }
    }
}
