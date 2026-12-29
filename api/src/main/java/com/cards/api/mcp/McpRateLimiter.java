package com.cards.api.mcp;

import com.cards.api.config.properties.RateLimitingConfig;
import com.cards.api.exception.domain.McpRateLimitExceededException;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Per-user token bucket guarding MCP tool calls (ADR-0006), so a runaway agent loop cannot
 * hammer the API. The bucket is keyed by user id (shared across that user's Agent Tokens) and
 * allows {@code MCP_RATE_LIMIT_PER_MINUTE} calls per minute (default 60), with greedy refill.
 * <p>
 * Only tool calls consume tokens: MCP transport traffic (handshake, {@code tools/list}) is not
 * limited. Buckets live in a bounded Caffeine cache (same bounds as the auth rate limiter) whose
 * idle TTL exceeds the full-refill time, so eviction never grants extra capacity.
 */
@Component
class McpRateLimiter {

    private static final Duration WINDOW = Duration.ofMinutes(1);

    private final long perMinute;
    private final Cache<Long, Bucket> buckets;

    McpRateLimiter(RateLimitingConfig rateLimitingConfig) {
        this.perMinute = rateLimitingConfig.getMcp().getPerMinute();
        this.buckets = Caffeine.newBuilder()
                .maximumSize(rateLimitingConfig.getCache().getMaximumSize())
                .expireAfterAccess(rateLimitingConfig.getCache().getExpireAfterAccess())
                .build();
    }

    void consume(Long userId) {
        Bucket bucket = buckets.get(userId, id -> createBucket());
        ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);
        if (!probe.isConsumed()) {
            long retryAfterSeconds = Math.max(1,
                    (probe.getNanosToWaitForRefill() + 999_999_999L) / 1_000_000_000L);
            throw new McpRateLimitExceededException(perMinute, retryAfterSeconds);
        }
    }

    private Bucket createBucket() {
        Bandwidth limit = Bandwidth.builder()
                .capacity(perMinute)
                .refillGreedy(perMinute, WINDOW)
                .build();
        return Bucket.builder()
                .addLimit(limit)
                .build();
    }
}
