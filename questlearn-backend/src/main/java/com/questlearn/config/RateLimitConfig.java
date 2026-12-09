package com.questlearn.config;

import com.questlearn.service.InMemoryRateLimitStore;
import com.questlearn.service.IpRateLimiter;
import com.questlearn.service.RateLimitStore;
import com.questlearn.service.RedisRateLimitStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Chooses where the per-client-address counters live.
 *
 * <p>In memory by default: that matches a single instance and needs no extra service.
 * With {@code RATE_LIMIT_REDIS_ENABLED=true} the counters go to Redis, so a second
 * instance counts the same budget instead of a fresh one. The limits themselves are
 * the same either way.</p>
 */
@Configuration
@Slf4j
public class RateLimitConfig {

    @Bean
    public RateLimitStore rateLimitStore(
            ObjectProvider<StringRedisTemplate> redisTemplate,
            @Value("${questlearn.ratelimit.redis.enabled:false}") boolean redisEnabled,
            @Value("${questlearn.ratelimit.redis.key-prefix:questlearn:ratelimit:}") String keyPrefix,
            @Value("${questlearn.ratelimit.max-tracked-buckets:20000}") int maxTrackedBuckets) {
        InMemoryRateLimitStore perInstance = new InMemoryRateLimitStore(maxTrackedBuckets);
        if (!redisEnabled) {
            return perInstance;
        }
        StringRedisTemplate redis = redisTemplate.getIfAvailable();
        if (redis == null) {
            log.warn("RATE_LIMIT_REDIS_ENABLED is true but no Redis client is configured. "
                    + "The per-address counters stay in this instance's memory.");
            return perInstance;
        }
        log.info("Per-address rate-limit counters are shared through Redis, keys under {}.", keyPrefix);
        return new RedisRateLimitStore(redis, keyPrefix, perInstance);
    }

    @Bean
    public IpRateLimiter ipRateLimiter(
            RateLimitStore rateLimitStore,
            @Value("${questlearn.ratelimit.window-minutes:60}") long windowMinutes,
            @Value("${questlearn.ratelimit.register-per-ip:20}") int registerLimit,
            @Value("${questlearn.ratelimit.verification-requests-per-ip:20}") int verificationRequestLimit,
            @Value("${questlearn.ratelimit.verification-confirms-per-ip:20}") int verificationConfirmLimit,
            @Value("${questlearn.ratelimit.verification-resends-per-ip:20}") int verificationResendLimit,
            @Value("${questlearn.ratelimit.reset-requests-per-ip:20}") int resetRequestLimit,
            @Value("${questlearn.ratelimit.reset-confirms-per-ip:20}") int resetConfirmLimit) {
        return new IpRateLimiter(rateLimitStore, windowMinutes, registerLimit,
                verificationRequestLimit, verificationConfirmLimit, verificationResendLimit,
                resetRequestLimit, resetConfirmLimit);
    }
}
