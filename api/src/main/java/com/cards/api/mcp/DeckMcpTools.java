package com.cards.api.mcp;

import com.cards.api.dto.request.CreateDeckRequest;
import com.cards.api.dto.request.CursorPaginationRequest;
import com.cards.api.dto.request.PatchDeckRequest;
import com.cards.api.dto.response.DeckResponse;
import com.cards.api.service.DeckService;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.data.domain.Window;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

/**
 * MCP tools exposing the connected user's decks (ADR-0006). Thin adapters over the existing
 * {@link DeckService} — all business rules (validations, pagination, ownership) live there.
 * Bean validation on the request DTOs runs with the same {@link jakarta.validation.Validator}
 * the REST controllers use via {@code @Valid}, so MCP callers face identical validation rules.
 * Each request DTO constrains a single field, so reporting the first violation matches what REST
 * would surface for the same payload.
 * <p>
 * Tool results are compact JSON payloads: an LLM consumes them, not a REST client.
 * Identity resolution, validation, serialization and cursor parsing live in {@link McpToolSupport}.
 */
@Component
public class DeckMcpTools {

    private final DeckService deckService;
    private final McpToolSupport support;

    public DeckMcpTools(DeckService deckService, McpToolSupport support) {
        this.deckService = deckService;
        this.support = support;
    }

    /**
     * Lists the token owner's decks with the same keyset scheme as the REST API
     * ({@code createdAt ASC, id ASC} tiebreaker). To fetch the next page, pass back
     * {@code lastId} and {@code cursorValue} from {@code pagination}.
     */
    @McpTool(name = "list_decks",
        description = "List the connected user's decks with keyset pagination. "
            + "To get the next page, pass pagination.lastId and pagination.cursorValue from the previous call.")
    public String listDecks(
        @McpToolParam(description = "Decks per page, 1-100 (default 15)", required = false) Integer pageSize,
        @McpToolParam(description = "ID of the last deck from the previous page", required = false) Long lastId,
        @McpToolParam(description = "createdAt of the last deck from the previous page, ISO-8601 instant", required = false)
        String cursorValue) {

        Long userId = support.requireUserId();
        Instant cursor = support.parseCursor(cursorValue);

        Window<DeckResponse> window = deckService.getDecks(userId,
            CursorPaginationRequest.forDecks(lastId, cursor, pageSize, null));

        List<DeckResponse> decks = window.stream().toList();
        DeckResponse last = decks.isEmpty() ? null : decks.get(decks.size() - 1);
        DeckPage page = new DeckPage(
            decks,
            new McpToolSupport.Pagination(support.hasNext(window, last), last == null ? null : last.id(),
                last == null ? null : last.createdAt()));

        return support.serialize(page);
    }

    /**
     * Creates a deck owned by the token owner. The {@link CreateDeckRequest} compact constructor
     * sanitizes the name exactly as in the REST flow; bean validation runs on the same DTO the
     * REST controllers validate, and business rules (duplicates, ownership) live in
     * {@link DeckService#create}.
     */
    @McpTool(name = "create_deck",
        description = "Create a new deck for the connected user. Returns the created deck, including its id.")
    public String createDeck(
        @McpToolParam(description = "Deck name, at most 100 characters", required = true) String name) {

        Long userId = support.requireUserId();
        CreateDeckRequest request = new CreateDeckRequest(name);
        support.validate(request);
        return support.serialize(deckService.create(userId, request));
    }

    /**
     * Renames one of the token owner's decks. A foreign or missing deck produce the same generic
     * "Deck not found" error content, decided by {@link DeckService#patch} — existence is never
     * revealed for decks the agent does not own.
     */
    @McpTool(name = "update_deck",
        description = "Rename one of the connected user's decks. Returns the updated deck.")
    public String updateDeck(
        @McpToolParam(description = "ID of the deck to rename", required = true) Long deckId,
        @McpToolParam(description = "New deck name, at most 100 characters", required = true) String name) {

        Long userId = support.requireUserId();
        PatchDeckRequest request = new PatchDeckRequest(name);
        support.validate(request);
        return support.serialize(deckService.patch(deckId, userId, request));
    }

    /**
     * Deletes one of the token owner's decks. Cascade removal of its cards is a DB referential
     * action (Flyway V1), the same path the REST endpoint takes via {@link DeckService#delete}.
     * A foreign or missing deck produce the same generic "Deck not found" error content.
     */
    @McpTool(name = "delete_deck",
        description = "Delete one of the connected user's decks. The deck's cards are removed with it.")
    public String deleteDeck(
        @McpToolParam(description = "ID of the deck to delete", required = true) Long deckId) {

        Long userId = support.requireUserId();
        deckService.delete(deckId, userId);
        return support.serialize(new DeletedDeck(deckId));
    }

    record DeletedDeck(boolean deleted, Long deckId) {
        DeletedDeck(Long deckId) {
            this(true, deckId);
        }
    }

    record DeckPage(List<DeckResponse> decks, McpToolSupport.Pagination pagination) {
    }
}
