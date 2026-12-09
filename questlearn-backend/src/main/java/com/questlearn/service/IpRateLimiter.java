package com.questlearn.service;

import com.questlearn.exception.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Per-client-address ceilings for the public endpoints that cost something even when
 * they are refused.
 *
 * <p>Sign-up hashes a placeholder password and sends a message; a confirmation or
 * reset request can be cycled through one address per victim, which the per-email
 * throttles never see because each address is fresh. The two redemption endpoints
 * are capped for the same reason: they are public, and a submitted token costs a
 * lookup and, on the confirmation path, a BCrypt hash before it can be refused.
 * Each of those paths has a rolling window per client address, counted before any
 * work is done, so a refused request neither mails nor hashes anything.</p>
 *
 * <p>State is in memory, which matches the single-instance deployment and the other
 * throttles; the nginx {@code limit_req} in front of the app stays as a coarse
 * backstop. The 429 says nothing about whether an address is registered.</p>
 */
@Service
public class IpRateLimiter {

    /** The public endpoints that get their own per-address window. */
    public enum Action {

        REGISTER("sign-up"),
        VERIFY_EMAIL_REQUEST("confirmation email"),
        VERIFY_EMAIL_RESEND("confirmation resend"),
        VERIFY_EMAIL_CONFIRM("confirmation link"),
        PASSWORD_RESET_REQUEST("password reset"),
        PASSWORD_RESET_CONFIRM("reset link");

        private final String description;

        Action(String description) {
            this.description = description;
        }

        String refusal() {
            return "Too many " + description
                    + " requests from this network. Try again in a few minutes.";
        }
    }

    private final Duration window;
    private final Map<Action, Integer> limits;
    private final int maxTrackedBuckets;

    /**
     * Ordered by last use, so the head is the bucket that has gone longest without
     * a request. That order is the whole of the bound; see {@link #dropOldestBuckets()}.
     */
    private final LinkedHashMap<String, Deque<Instant>> hits =
            new LinkedHashMap<>(16, 0.75f, true);

    public IpRateLimiter(@Value("${questlearn.ratelimit.window-minutes:60}") long windowMinutes,
                         @Value("${questlearn.ratelimit.register-per-ip:20}") int registerLimit,
                         @Value("${questlearn.ratelimit.verification-requests-per-ip:20}") int verificationRequestLimit,
                         @Value("${questlearn.ratelimit.verification-confirms-per-ip:20}") int verificationConfirmLimit,
                         @Value("${questlearn.ratelimit.verification-resends-per-ip:20}") int verificationResendLimit,
                         @Value("${questlearn.ratelimit.reset-requests-per-ip:20}") int resetRequestLimit,
                         @Value("${questlearn.ratelimit.reset-confirms-per-ip:20}") int resetConfirmLimit,
                         @Value("${questlearn.ratelimit.max-tracked-buckets:20000}") int maxTrackedBuckets) {
        this.window = Duration.ofMinutes(Math.max(1, windowMinutes));
        this.limits = Map.of(
                Action.REGISTER, Math.max(1, registerLimit),
                Action.VERIFY_EMAIL_REQUEST, Math.max(1, verificationRequestLimit),
                Action.VERIFY_EMAIL_RESEND, Math.max(1, verificationResendLimit),
                Action.VERIFY_EMAIL_CONFIRM, Math.max(1, verificationConfirmLimit),
                Action.PASSWORD_RESET_REQUEST, Math.max(1, resetRequestLimit),
                Action.PASSWORD_RESET_CONFIRM, Math.max(1, resetConfirmLimit));
        this.maxTrackedBuckets = Math.max(1, maxTrackedBuckets);
    }

    /** @throws ApiException 429 when this address has used up its window. */
    public void assertAllowed(Action action, String clientAddress) {
        String address = clientAddress == null || clientAddress.isBlank()
                ? "unknown"
                : clientAddress.trim();
        if (!allow(action, address)) {
            throw ApiException.tooManyRequests(action.refusal());
        }
    }

    private boolean allow(Action action, String address) {
        Instant now = Instant.now();
        Instant cutoff = now.minus(window);
        String key = action.name() + '|' + address;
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
            if (recent.size() >= limits.get(action)) {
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

    /** Number of buckets held now; for tests. */
    int trackedBuckets() {
        synchronized (hits) {
            return hits.size();
        }
    }
}
