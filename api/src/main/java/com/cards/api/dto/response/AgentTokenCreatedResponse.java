package com.cards.api.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

/**
 * Response of the agent token creation call. The raw {@code token} value is returned once,
 * here, and can never be retrieved again afterwards.
 */
public record AgentTokenCreatedResponse(
    @Schema(description = "Opaque agent token value — shown only once, at creation", example = "fat_5Yw2r3Jp9xQz1vLmKd8sTnB4hG6cE0aU7iO5tR2sXwY")
    String token,
    @Schema(description = "Agent token id", example = "3")
    Long id,
    @Schema(description = "Agent token name", example = "Claude Code")
    String name,
    @Schema(description = "Creation timestamp (ISO 8601)", example = "2026-01-01T00:00:00Z")
    Instant createdAt
) {
}
