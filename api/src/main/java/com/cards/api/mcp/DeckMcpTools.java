package com.cards.api.mcp;

import com.cards.api.dto.SecurityUser;
import com.cards.api.dto.request.CursorPaginationRequest;
import com.cards.api.dto.response.DeckResponse;
import com.cards.api.service.DeckService;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.data.domain.Window;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;

/**
 * MCP tools exposing the connected user's decks (ADR-0006). Thin adapters over the existing
 * {@link DeckService} — all business rules (validations, pagination, ownership) live there.
 * <p>
 * The acting user comes from the {@link SecurityContextHolder}, populated by the
 * {@code AgentTokenAuthenticationFilter} for {@code /mcp/**} traffic. Tools therefore only ever
 * reach the token owner's data; another user's deck is indistinguishable from a missing one.
 * <p>
 * Tool results are compact JSON payloads: an LLM consumes them, not a REST client.
 */
@Component
public class DeckMcpTools {

    private final DeckService deckService;
    private final JsonMapper jsonMapper;

    public DeckMcpTools(DeckService deckService, JsonMapper jsonMapper) {
        this.deckService = deckService;
        this.jsonMapper = jsonMapper;
    }

    /**
     * Lists the token owner's decks with the same keyset scheme as the REST API
     * ({@code createdAt ASC, id ASC} tiebreaker). To fetch the next page, pass back
     * {@code lastId} and {@code cursorValue} from {@code pagination}.
     */
    @McpTool(name = "list_decks",
        description = "List the connected user's flashcard decks with keyset pagination. "
            + "To get the next page, pass pagination.lastId and pagination.cursorValue from the previous call.")
    public String listDecks(
        @McpToolParam(description = "Decks per page, 1-100 (default 15)", required = false) Integer pageSize,
        @McpToolParam(description = "ID of the last deck from the previous page", required = false) Long lastId,
        @McpToolParam(description = "createdAt of the last deck from the previous page, ISO-8601 instant", required = false)
        String cursorValue) {

        Long userId = requireUserId();
        Instant cursor = parseCursor(cursorValue);

        Window<DeckResponse> window = deckService.getDecks(userId,
            CursorPaginationRequest.forDecks(lastId, cursor, pageSize, null));

        List<DeckResponse> decks = window.stream().toList();
        DeckResponse last = decks.isEmpty() ? null : decks.get(decks.size() - 1);
        DeckPage page = new DeckPage(
            decks,
            new Pagination(hasNext(window, last), last == null ? null : last.id(),
                last == null ? null : last.createdAt()));

        try {
            return jsonMapper.writeValueAsString(page);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize list_decks result", ex);
        }
    }

    private Long requireUserId() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof SecurityUser securityUser) {
            return securityUser.userId();
        }
        // Unreachable through /mcp: the Agent Token filter always leaves an authenticated user.
        throw new IllegalStateException("No authenticated agent identity for MCP tool call");
    }

    private Instant parseCursor(String cursorValue) {
        if (cursorValue == null || cursorValue.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(cursorValue);
        } catch (DateTimeParseException ex) {
            // Conveyed to the model as tool error-content so it can self-correct the parameter.
            throw new IllegalArgumentException(
                "cursorValue must be an ISO-8601 instant, e.g. 2026-05-19T10:30:00Z", ex);
        }
    }

    private boolean hasNext(Window<DeckResponse> window, DeckResponse last) {
        return window.hasNext() && last != null;
    }

    record DeckPage(List<DeckResponse> decks, Pagination pagination) {
    }

    record Pagination(boolean hasNext, Long lastId, Instant cursorValue) {
    }
}
