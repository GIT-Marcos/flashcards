package com.cards.api.mcp;

import com.cards.api.dto.SecurityUser;
import com.cards.api.security.AgentTokenAuthenticationDetails;
import com.cards.api.service.AgentTokenService;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Window;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Shared plumbing for the MCP tool adapters: identity resolution from the {@link SecurityContextHolder},
 * bean validation with the same {@link Validator} the REST controllers use, compact JSON serialization
 * with the MCP stack's Jackson 3 {@link JsonMapper}, and keyset-cursor parsing.
 * <p>
 * The acting user comes from the {@link SecurityContextHolder}, populated by the
 * {@code AgentTokenAuthenticationFilter} for {@code /mcp/**} traffic, so tools only ever reach the
 * token owner's data: another user's resource is indistinguishable from a missing one.
 */
@Component
class McpToolSupport {

    private static final Logger log = LoggerFactory.getLogger(McpToolSupport.class);

    private final JsonMapper jsonMapper;
    private final Validator validator;
    private final McpRateLimiter rateLimiter;
    private final AgentTokenService agentTokenService;

    McpToolSupport(JsonMapper jsonMapper, Validator validator, McpRateLimiter rateLimiter,
                   AgentTokenService agentTokenService) {
        this.jsonMapper = jsonMapper;
        this.validator = validator;
        this.rateLimiter = rateLimiter;
        this.agentTokenService = agentTokenService;
    }

    /**
     * Runs one MCP tool call for the authenticated agent: resolves the acting user and token,
     * enforces that user's tool-call rate limit before the action touches any data, and on
     * success records the token's {@code lastUsedAt} (throttled, best effort).
     */
    <T> T executeTool(Function<Long, T> action) {
        AgentIdentity identity = requireAgentIdentity();
        rateLimiter.consume(identity.userId());
        T result = action.apply(identity.userId());
        touchLastUsed(identity.tokenId());
        return result;
    }

    /**
     * Resolves the acting user and token from the {@link SecurityContextHolder}. Unreachable
     * through /mcp: the Agent Token filter always leaves an authenticated user plus token details.
     */
    private AgentIdentity requireAgentIdentity() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null
                && authentication.getPrincipal() instanceof SecurityUser securityUser
                && authentication.getDetails() instanceof AgentTokenAuthenticationDetails details) {
            return new AgentIdentity(securityUser.userId(), details.tokenId());
        }
        throw new IllegalStateException("No authenticated agent identity for MCP tool call");
    }

    private record AgentIdentity(Long userId, Long tokenId) {
    }

    private void touchLastUsed(Long tokenId) {
        try {
            agentTokenService.touchLastUsed(tokenId);
        } catch (RuntimeException ex) {
            log.warn("Could not update lastUsedAt for agent token {}: {}", tokenId, ex.getMessage());
        }
    }

    /**
     * Bean validation on the same DTOs the REST controllers validate via {@code @Valid}; reports the first violation.
     */
    <T> void validate(T request) {
        Set<ConstraintViolation<T>> violations = validator.validate(request);
        if (!violations.isEmpty()) {
            throw new IllegalArgumentException(violations.iterator().next().getMessage());
        }
    }

    /**
     * Serializes a tool result as compact JSON for LLM consumption (Jackson 3, the MCP stack's mapper).
     */
    String serialize(Object payload) {
        try {
            return jsonMapper.writeValueAsString(payload);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize MCP tool result", ex);
        }
    }

    /**
     * Parses the ISO-8601 keyset cursor; malformed values become helpful error content so the model can self-correct.
     */
    Instant parseCursor(String cursorValue) {
        if (cursorValue == null || cursorValue.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(cursorValue);
        } catch (DateTimeParseException ex) {
            throw new IllegalArgumentException(
                    "cursorValue must be an ISO-8601 instant, e.g. 2026-05-19T10:30:00Z", ex);
        }
    }

    /**
     * Builds the keyset page payload shared by every list tool: the items under the given field
     * name plus the cursor bookkeeping, anchored on the page's last item.
     */
    <T> Map<String, Object> page(String itemsField, Window<T> window,
                                 Function<T, Long> idOf, Function<T, Instant> cursorOf) {
        List<T> items = window.stream().toList();
        T last = items.isEmpty() ? null : items.get(items.size() - 1);
        return Map.of(itemsField, items, "pagination", new Pagination(
            hasNextPage(window, last),
            last == null ? null : idOf.apply(last),
            last == null ? null : cursorOf.apply(last)));
    }

    /**
     * True when the window has a next page anchored on a non-empty last item.
     */
    <T> boolean hasNextPage(Window<T> window, T last) {
        return window.hasNext() && last != null;
    }

    /**
     * Cursor bookkeeping shared by every list tool; each tool names its own items field in JSON.
     */
    record Pagination(boolean hasNext, Long lastId, Instant cursorValue) {
    }

    /**
     * Shape of a successful single-resource delete, shared by delete_deck and delete_card.
     */
    record Deleted(boolean deleted, Long id) {
        Deleted(Long id) {
            this(true, id);
        }
    }
}
