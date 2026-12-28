package com.cards.api.dto.request;

import com.cards.api.util.StringUtils;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateAgentTokenRequest(
    @Schema(description = "Human-readable name to identify the agent connection", example = "Claude Code", minLength = 1, maxLength = 100)
    @NotBlank(message = "The agent token name is required")
    @Size(max = 100, message = "The agent token name must be at most 100 characters")
    String name
) {
    public CreateAgentTokenRequest {
        name = StringUtils.sanitizeString(name);
    }
}
