package com.questlearn.service;

import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The Redis store decides from the script's answer and keys each bucket by action and
 * address, so two instances ask the same key. When Redis cannot answer, the hit is
 * counted locally instead of being refused or passed without a check.
 */
class RedisRateLimitStoreTest {

    private static final Duration WINDOW = Duration.ofMinutes(60);

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final InMemoryRateLimitStore localWindow = new InMemoryRateLimitStore(100);
    private final RedisRateLimitStore store =
            new RedisRateLimitStore(redis, "ql:rl:", localWindow);

    @Test
    void aCountedHitIsAllowedAndUsesOneKeyPerActionAndAddress() {
        when(redis.execute(script(), anyList(), any(Object[].class))).thenReturn(1L);

        assertTrue(store.recordIfAllowed("REGISTER", "203.0.113.10", WINDOW, 3));

        // The action is part of the key, so one action's budget cannot spend another's.
        verify(redis).execute(script(), eq(List.of("ql:rl:REGISTER|203.0.113.10")),
                any(Object[].class));
    }

    @Test
    void theScriptArgumentsAreStrings() {
        // StringRedisTemplate serialises script arguments with the String serializer,
        // which casts: a number here throws at request time instead of counting.
        Object[] arguments = recordAndCaptureArguments(1L);

        assertEquals("3600000", arguments[2]);
        assertEquals("3", arguments[3]);
        assertInstanceOf(String.class, arguments[4]);
    }

    @Test
    void aFullBucketIsRefused() {
        when(redis.execute(script(), anyList(), any(Object[].class))).thenReturn(0L);

        assertFalse(store.recordIfAllowed("REGISTER", "203.0.113.10", WINDOW, 3));
    }

    @Test
    void anUnavailableRedisCountsLocallyInsteadOfFailingTheRequest() {
        when(redis.execute(script(), anyList(), any(Object[].class)))
                .thenThrow(new QueryTimeoutException("no reply"));

        assertTrue(store.recordIfAllowed("REGISTER", "203.0.113.10", WINDOW, 2));
        assertTrue(store.recordIfAllowed("REGISTER", "203.0.113.10", WINDOW, 2));
        assertFalse(store.recordIfAllowed("REGISTER", "203.0.113.10", WINDOW, 2));

        // The same ceiling was applied, just from this instance's window.
        assertEquals(1, localWindow.trackedBuckets());
        assertEquals(-1, store.trackedBuckets());
    }

    @Test
    void anEmptyRedisAnswerAlsoFallsBackToTheLocalWindow() {
        when(redis.execute(script(), anyList(), any(Object[].class))).thenReturn((Long) null);

        assertTrue(store.recordIfAllowed("REGISTER", "203.0.113.10", WINDOW, 2));
        assertEquals(1, localWindow.trackedBuckets());
    }

    /** Runs one call that Redis answers with {@code result} and returns its arguments. */
    private Object[] recordAndCaptureArguments(long result) {
        Object[][] captured = new Object[1][];
        when(redis.execute(script(), anyList(), any(Object[].class))).thenAnswer(call -> {
            captured[0] = argumentsOf(call);
            return result;
        });

        assertTrue(store.recordIfAllowed("REGISTER", "203.0.113.10", WINDOW, 3));
        return captured[0];
    }

    /** Mockito expands the varargs, so [0] is the script, [1] the keys, then each one. */
    private static Object[] argumentsOf(InvocationOnMock call) {
        return call.getArguments();
    }

    /** A typed {@code any()} for the script argument. */
    @SuppressWarnings("unchecked")
    private static RedisScript<Long> script() {
        return (RedisScript<Long>) any(RedisScript.class);
    }
}
