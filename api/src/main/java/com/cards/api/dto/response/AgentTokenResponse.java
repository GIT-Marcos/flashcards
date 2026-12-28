package com.cards.api.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;

/**
 * Metadata of an active agent token. Never carries the token value or its hash.
 */
public record AgentTokenResponse(
    @Schema(description = "Agent token id", example = "3")
    Long id,
    @Schema(description = "Agent token name", example = "Claude Code")
    String name,
    @Schema(description = "Creation timestamp (ISO 8601)", example = "2026-01-01T00:00:00Z")
    Instant createdAt,
    @Schema(description = "Last time the token authenticated a tool call (ISO 8601), null if never used", example = "2026-01-02T10:00:00Z")
    Instant lastUsedAt
) {
}
