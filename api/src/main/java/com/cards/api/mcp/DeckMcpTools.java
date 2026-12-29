package com.cards.api.mcp;

import com.cards.api.dto.SecurityUser;
import com.cards.api.dto.request.CreateDeckRequest;
import com.cards.api.dto.request.CursorPaginationRequest;
import com.cards.api.dto.request.PatchDeckRequest;
import com.cards.api.dto.response.DeckResponse;
import com.cards.api.service.DeckService;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.data.domain.Window;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Set;

/**
 * MCP tools exposing the connected user's decks (ADR-0006). Thin adapters over the existing
 * {@link DeckService} — all business rules (validations, pagination, ownership) live there.
 * Bean validation on the request DTOs runs here with the same {@link jakarta.validation.Validator}
 * the REST controllers use via {@code @Valid}, so MCP callers face identical validation rules.
 * Each request DTO constrains a single field, so reporting the first violation matches what REST
 * would surface for the same payload.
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
    private final Validator validator;

    public DeckMcpTools(DeckService deckService, JsonMapper jsonMapper, Validator validator) {
        this.deckService = deckService;
        this.jsonMapper = jsonMapper;
        this.validator = validator;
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

        return serialize(page);
    }

    private String serialize(Object payload) {
        try {
            return jsonMapper.writeValueAsString(payload);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to serialize MCP tool result", ex);
        }
    }

    /**
     * Creates a deck owned by the token owner. The {@link CreateDeckRequest} compact constructor
     * sanitizes the name exactly as in the REST flow; bean validation runs on the same DTO the
     * REST controllers validate, and business rules (duplicates, ownership) live in
     * {@link DeckService#create}.
     */
    @McpTool(name = "create_deck",
        description = "Create a new flashcard deck for the connected user. Returns the created deck, including its id.")
    public String createDeck(
        @McpToolParam(description = "Deck name, at most 100 characters", required = true) String name) {

        Long userId = requireUserId();
        CreateDeckRequest request = new CreateDeckRequest(name);
        validate(request);
        return serialize(deckService.create(userId, request));
    }

    /**
     * Renames one of the token owner's decks. A foreign or missing deck produce the same generic
     * "Deck not found" error content, decided by {@link DeckService#patch} — existence is never
     * revealed for decks the agent does not own.
     */
    @McpTool(name = "update_deck",
        description = "Rename one of the connected user's flashcard decks. Returns the updated deck.")
    public String updateDeck(
        @McpToolParam(description = "ID of the deck to rename", required = true) Long deckId,
        @McpToolParam(description = "New deck name, at most 100 characters", required = true) String name) {

        Long userId = requireUserId();
        PatchDeckRequest request = new PatchDeckRequest(name);
        validate(request);
        return serialize(deckService.patch(deckId, userId, request));
    }

    /**
     * Deletes one of the token owner's decks. Cascade removal of its cards is a DB referential
     * action (Flyway V1), the same path the REST endpoint takes via {@link DeckService#delete}.
     * A foreign or missing deck produce the same generic "Deck not found" error content.
     */
    @McpTool(name = "delete_deck",
        description = "Delete one of the connected user's flashcard decks. The deck's cards are removed with it.")
    public String deleteDeck(
        @McpToolParam(description = "ID of the deck to delete", required = true) Long deckId) {

        Long userId = requireUserId();
        deckService.delete(deckId, userId);
        return serialize(new DeletedDeck(deckId));
    }

    record DeletedDeck(boolean deleted, Long deckId) {
        DeletedDeck(Long deckId) {
            this(true, deckId);
        }
    }

    private <T> void validate(T request) {
        Set<ConstraintViolation<T>> violations = validator.validate(request);
        if (!violations.isEmpty()) {
            throw new IllegalArgumentException(violations.iterator().next().getMessage());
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
