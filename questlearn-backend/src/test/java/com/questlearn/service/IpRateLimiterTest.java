package com.questlearn.service;

import com.questlearn.exception.ApiException;
import com.questlearn.service.IpRateLimiter.Action;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IpRateLimiterTest {

    /**
     * Per address: two sign-ups, three confirmation requests, two confirmation
     * resends, two confirmation redemptions, four reset requests and three reset
     * redemptions.
     */
    private final IpRateLimiter limiter = new IpRateLimiter(60, 2, 3, 2, 2, 4, 3, 20_000);

    @Test
    void signUpsFromOneAddressAreCapped() {
        limiter.assertAllowed(Action.REGISTER, "203.0.113.10");
        limiter.assertAllowed(Action.REGISTER, "203.0.113.10");

        ApiException refused = assertThrows(ApiException.class,
                () -> limiter.assertAllowed(Action.REGISTER, "203.0.113.10"));

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, refused.getStatus());
        assertTrue(refused.getMessage().contains("sign-up"));
    }

    @Test
    void anotherAddressHasItsOwnBudget() {
        limiter.assertAllowed(Action.REGISTER, "203.0.113.10");
        limiter.assertAllowed(Action.REGISTER, "203.0.113.10");
        assertThrows(ApiException.class,
                () -> limiter.assertAllowed(Action.REGISTER, "203.0.113.10"));

        limiter.assertAllowed(Action.REGISTER, "203.0.113.11");
    }

    @Test
    void eachActionIsCountedSeparately() {
        for (int attempt = 0; attempt < 2; attempt++) {
            limiter.assertAllowed(Action.REGISTER, "203.0.113.10");
        }
        assertThrows(ApiException.class,
                () -> limiter.assertAllowed(Action.REGISTER, "203.0.113.10"));

        // The sign-up budget being spent must not lock the same address out of the
        // confirmation and reset paths (or the other way round).
        for (int attempt = 0; attempt < 3; attempt++) {
            limiter.assertAllowed(Action.VERIFY_EMAIL_REQUEST, "203.0.113.10");
        }
        assertThrows(ApiException.class,
                () -> limiter.assertAllowed(Action.VERIFY_EMAIL_REQUEST, "203.0.113.10"));

        for (int attempt = 0; attempt < 2; attempt++) {
            limiter.assertAllowed(Action.VERIFY_EMAIL_RESEND, "203.0.113.10");
        }
        assertThrows(ApiException.class,
                () -> limiter.assertAllowed(Action.VERIFY_EMAIL_RESEND, "203.0.113.10"));

        for (int attempt = 0; attempt < 4; attempt++) {
            limiter.assertAllowed(Action.PASSWORD_RESET_REQUEST, "203.0.113.10");
        }
        assertThrows(ApiException.class,
                () -> limiter.assertAllowed(Action.PASSWORD_RESET_REQUEST, "203.0.113.10"));

        // Redeeming a link is counted apart from asking for one, in both flows.
        for (int attempt = 0; attempt < 2; attempt++) {
            limiter.assertAllowed(Action.VERIFY_EMAIL_CONFIRM, "203.0.113.10");
        }
        assertThrows(ApiException.class,
                () -> limiter.assertAllowed(Action.VERIFY_EMAIL_CONFIRM, "203.0.113.10"));

        for (int attempt = 0; attempt < 3; attempt++) {
            limiter.assertAllowed(Action.PASSWORD_RESET_CONFIRM, "203.0.113.10");
        }
        assertThrows(ApiException.class,
                () -> limiter.assertAllowed(Action.PASSWORD_RESET_CONFIRM, "203.0.113.10"));
    }

    @Test
    void aRedemptionRefusalNamesTheLinkNotThePassword() {
        limiter.assertAllowed(Action.VERIFY_EMAIL_CONFIRM, "203.0.113.10");
        limiter.assertAllowed(Action.VERIFY_EMAIL_CONFIRM, "203.0.113.10");

        ApiException refused = assertThrows(ApiException.class,
                () -> limiter.assertAllowed(Action.VERIFY_EMAIL_CONFIRM, "203.0.113.10"));

        assertEquals(HttpStatus.TOO_MANY_REQUESTS, refused.getStatus());
        assertTrue(refused.getMessage().contains("confirmation link"));
    }

    @Test
    void aFloodOfAddressesCannotGrowTheTablePastItsBound() {
        IpRateLimiter bounded = new IpRateLimiter(60, 2, 3, 2, 2, 4, 3, 5);

        for (int host = 1; host <= 200; host++) {
            int last = host;
            assertDoesNotThrow(() -> bounded.assertAllowed(Action.REGISTER, "198.51.100." + last));
            assertTrue(bounded.trackedBuckets() <= 5);
        }
    }

    @Test
    void aNewcomerIsServedWhileTheTableIsFull() {
        IpRateLimiter bounded = new IpRateLimiter(60, 2, 3, 2, 2, 4, 3, 2);
        bounded.assertAllowed(Action.REGISTER, "203.0.113.1");
        bounded.assertAllowed(Action.REGISTER, "203.0.113.2");
        assertEquals(2, bounded.trackedBuckets());

        // An attacker filling every bucket must not turn the next client away.
        assertDoesNotThrow(() -> bounded.assertAllowed(Action.REGISTER, "203.0.113.3"));
        assertDoesNotThrow(() -> bounded.assertAllowed(Action.PASSWORD_RESET_REQUEST, "203.0.113.4"));
        assertEquals(2, bounded.trackedBuckets());
    }

    @Test
    void twoLimitersOverOneStoreShareOneBudget() {
        // The property the Redis store adds: a second instance counts the same window
        // instead of giving the same address a fresh one.
        InMemoryRateLimitStore shared = new InMemoryRateLimitStore(20_000);
        IpRateLimiter first = new IpRateLimiter(shared, 60, 2, 3, 2, 2, 4, 3);
        IpRateLimiter second = new IpRateLimiter(shared, 60, 2, 3, 2, 2, 4, 3);

        first.assertAllowed(Action.REGISTER, "203.0.113.10");
        second.assertAllowed(Action.REGISTER, "203.0.113.10");

        ApiException refused = assertThrows(ApiException.class,
                () -> first.assertAllowed(Action.REGISTER, "203.0.113.10"));
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, refused.getStatus());
    }

    @Test
    void theBucketUsedLongestAgoIsTheOneDropped() {
        IpRateLimiter bounded = new IpRateLimiter(60, 2, 3, 2, 2, 4, 3, 2);
        bounded.assertAllowed(Action.REGISTER, "203.0.113.1");
        bounded.assertAllowed(Action.REGISTER, "203.0.113.1");
        assertThrows(ApiException.class,
                () -> bounded.assertAllowed(Action.REGISTER, "203.0.113.1"));

        // Two later arrivals push out the address that has been quiet the longest.
        bounded.assertAllowed(Action.REGISTER, "203.0.113.2");
        bounded.assertAllowed(Action.REGISTER, "203.0.113.3");
        assertEquals(2, bounded.trackedBuckets());

        assertDoesNotThrow(() -> bounded.assertAllowed(Action.REGISTER, "203.0.113.1"));
    }
}
