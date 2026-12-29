package com.cards.api.exception.domain;

import org.springframework.http.HttpStatus;

/**
 * Raised when a user exceeds the MCP tool-call rate limit. Surfaces to the agent as tool
 * error-content (never as a 500) with a clear message and retry hint.
 */
public class McpRateLimitExceededException extends DomainException {

    public McpRateLimitExceededException(long limitPerMinute, long retryAfterSeconds) {
        super("Rate limit exceeded: at most %d MCP tool calls per minute. Try again in %d seconds."
                .formatted(limitPerMinute, retryAfterSeconds), HttpStatus.TOO_MANY_REQUESTS);
    }
}
