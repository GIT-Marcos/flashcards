package com.cards.api.controller.user;

import com.cards.api.dto.SecurityUser;
import com.cards.api.dto.request.CreateAgentTokenRequest;
import com.cards.api.dto.response.AgentTokenCreatedResponse;
import com.cards.api.dto.response.AgentTokenResponse;
import com.cards.api.service.AgentTokenService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@Tag(name = "Agent Tokens", description = "Lifecycle of the current user's AI agent credentials (see ADR-0006)")
@RestController
@RequestMapping("/users/me/agent-tokens")
public class AgentTokenController {

    private final AgentTokenService agentTokenService;

    public AgentTokenController(AgentTokenService agentTokenService) {
        this.agentTokenService = agentTokenService;
    }

    @Operation(summary = "Create an agent token",
            description = "Creates an active agent token and returns its opaque value once. "
                    + "The value is stored only as a SHA-256 hash and can never be retrieved again. "
                    + "A maximum of 5 active tokens per user is enforced.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Agent token created — token value shown once"),
            @ApiResponse(responseCode = "400", description = "Validation error — ProblemDetail"),
            @ApiResponse(responseCode = "401", description = "Unauthorized — ProblemDetail"),
            @ApiResponse(responseCode = "409", description = "Active token cap (5) exceeded — ProblemDetail")
    })
    @PostMapping
    public ResponseEntity<AgentTokenCreatedResponse> create(
            @Parameter(hidden = true) @AuthenticationPrincipal SecurityUser securityUser,
            @RequestBody @Valid CreateAgentTokenRequest request) {
        AgentTokenCreatedResponse response = agentTokenService.create(securityUser.userId(), request.name());
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @Operation(summary = "List active agent tokens",
            description = "Lists the user's active (non-revoked) agent tokens with metadata. "
                    + "Never includes the token value or its hash.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Active agent tokens listed"),
            @ApiResponse(responseCode = "401", description = "Unauthorized — ProblemDetail")
    })
    @GetMapping
    public ResponseEntity<List<AgentTokenResponse>> list(
            @Parameter(hidden = true) @AuthenticationPrincipal SecurityUser securityUser) {
        return ResponseEntity.ok(agentTokenService.list(securityUser.userId()));
    }

    @Operation(summary = "Revoke an agent token",
            description = "Revokes the agent token by id, so connections using it stop working immediately. "
                    + "Idempotent: revoking an already-revoked token still returns 204. "
                    + "Tokens of other users are not visible: unknown or foreign ids return 404.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "Agent token revoked"),
            @ApiResponse(responseCode = "401", description = "Unauthorized — ProblemDetail"),
            @ApiResponse(responseCode = "404", description = "Agent token not found — ProblemDetail")
    })
    @DeleteMapping("/{tokenId}")
    public ResponseEntity<Void> revoke(
            @Parameter(hidden = true) @AuthenticationPrincipal SecurityUser securityUser,
            @PathVariable Long tokenId) {
        agentTokenService.revoke(securityUser.userId(), tokenId);
        return ResponseEntity.noContent().build();
    }
}
