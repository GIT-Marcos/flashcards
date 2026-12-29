package com.cards.api.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

/**
 * Result of a bulk card creation (the agent-friendly flow exposed to MCP tools):
 * invalid or duplicated cards are skipped instead of failing the whole call,
 * and both counts are reported so the caller keeps feedback about what was created.
 */
public record CardBulkCreateResponse(
    @Schema(description = "Cards that were created, with their ids") List<CardResponse> created,

    @Schema(description = "Number of cards created", example = "18")
    int createdCount,

    @Schema(description = "Number of cards skipped (invalid or duplicated front)", example = "2")
    int skippedCount
) {
}
