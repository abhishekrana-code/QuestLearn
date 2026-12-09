package com.questlearn.service;

import com.questlearn.exception.ApiException;

import java.time.Duration;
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
 * <p>This class owns the ceilings and the refusal text. The counts themselves live in
 * a {@link RateLimitStore}: in this process by default, or in Redis when
 * {@code RATE_LIMIT_REDIS_ENABLED=true}, which makes every instance count one shared
 * window. The nginx {@code limit_req} in front of the app stays as a coarse backstop.
 * The 429 says nothing about whether an address is registered.</p>
 */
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

    private final RateLimitStore store;
    private final Duration window;
    private final Map<Action, Integer> limits;

    /**
     * A limiter over the store it is given, so every instance that shares the store
     * shares the budget.
     */
    public IpRateLimiter(RateLimitStore store,
                         long windowMinutes,
                         int registerLimit,
                         int verificationRequestLimit,
                         int verificationConfirmLimit,
                         int verificationResendLimit,
                         int resetRequestLimit,
                         int resetConfirmLimit) {
        this.store = store;
        this.window = Duration.ofMinutes(Math.max(1, windowMinutes));
        this.limits = Map.of(
                Action.REGISTER, Math.max(1, registerLimit),
                Action.VERIFY_EMAIL_REQUEST, Math.max(1, verificationRequestLimit),
                Action.VERIFY_EMAIL_RESEND, Math.max(1, verificationResendLimit),
                Action.VERIFY_EMAIL_CONFIRM, Math.max(1, verificationConfirmLimit),
                Action.PASSWORD_RESET_REQUEST, Math.max(1, resetRequestLimit),
                Action.PASSWORD_RESET_CONFIRM, Math.max(1, resetConfirmLimit));
    }

    /** A limiter over this process's own bounded table; used by tests. */
    public IpRateLimiter(long windowMinutes,
                         int registerLimit,
                         int verificationRequestLimit,
                         int verificationConfirmLimit,
                         int verificationResendLimit,
                         int resetRequestLimit,
                         int resetConfirmLimit,
                         int maxTrackedBuckets) {
        this(new InMemoryRateLimitStore(maxTrackedBuckets), windowMinutes, registerLimit,
                verificationRequestLimit, verificationConfirmLimit, verificationResendLimit,
                resetRequestLimit, resetConfirmLimit);
    }

    /** @throws ApiException 429 when this address has used up its window. */
    public void assertAllowed(Action action, String clientAddress) {
        String address = clientAddress == null || clientAddress.isBlank()
                ? "unknown"
                : clientAddress.trim();
        if (!store.recordIfAllowed(action.name(), address, window, limits.get(action))) {
            throw ApiException.tooManyRequests(action.refusal());
        }
    }

    /** Number of buckets held in this process; for tests. -1 when the store is remote. */
    int trackedBuckets() {
        return store.trackedBuckets();
    }
}
