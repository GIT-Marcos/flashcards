package com.cards.api.mcp;

import com.cards.api.dto.request.CreateCardRequest;
import com.cards.api.dto.request.CursorPaginationRequest;
import com.cards.api.dto.request.PatchCardRequest;
import com.cards.api.dto.response.CardResponse;
import com.cards.api.service.CardService;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.data.domain.Window;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

/**
 * MCP tools exposing the connected user's cards (ADR-0006). Thin adapters over the existing
 * {@link CardService} — all business rules (bulk limits, validations, pagination, ownership)
 * live there. {@code create_cards} is the bulk agent flow: 1-50 cards in one call, with invalid
 * or duplicated cards skipped and both counts reported, so an agent can create a whole batch
 * (e.g. cards generated from a document it read) in a single round-trip.
 * <p>
 * Validations are identical to the REST API: {@code create_cards} delegates them to
 * {@link CardService#createBulk} via {@link CardInput}, whose schema deliberately carries no
 * length constraints — if it advertised {@code maxLength}, the MCP SDK's schema validator would
 * reject the whole call before the tool runs, and the skip-invalid-cards behavior would be
 * unreachable. The limits are stated in the parameter descriptions instead.
 * {@code update_card} bean-validates the same {@link PatchCardRequest} the REST controllers
 * validate via {@code @Valid}. A foreign resource is indistinguishable from a missing one
 * ("Card not found" / "Deck not found").
 * <p>
 * Identity resolution, validation, serialization and cursor parsing live in {@link McpToolSupport}.
 */
@Component
public class CardMcpTools {

    private final CardService cardService;
    private final McpToolSupport support;

    public CardMcpTools(CardService cardService, McpToolSupport support) {
        this.cardService = cardService;
        this.support = support;
    }

    /**
     * Creates 1-50 cards in one of the token owner's decks in a single call. Cards that fail the
     * same bean validation as REST (front ≤255, back ≤5000) or duplicate an existing front
     * (case-insensitive, in the deck or within the batch) are skipped; the result reports the
     * created cards (with ids) and the skipped count, so the agent keeps feedback about the batch.
     */
    @McpTool(name = "create_cards",
            description = "Create 1-50 cards in one of the connected user's decks in a single call. "
                    + "Cards that are empty, too long (front >255 or back >5000) or duplicate a front already "
                    + "in the deck are skipped; the result lists the created cards and reports the skipped count.")
    public String createCards(
            @McpToolParam(description = "ID of the deck to add the cards to", required = true) Long deckId,
            @McpToolParam(description = "Cards to create, between 1 and 50 items, each with front (at most 255 characters) and back (at most 5000 characters)",
                    required = true) List<CardInput> cards) {

        Long userId = support.requireUserId();
        List<CreateCardRequest> requests = cards == null ? null : cards.stream()
                .map(input -> new CreateCardRequest(input.front(), input.back()))
                .toList();
        return support.serialize(cardService.createBulk(deckId, userId, requests));
    }

    /**
     * Returns a single card. Ownership is enforced by {@link CardService#getById} — a foreign card
     * and a missing one produce the same generic "Card not found" error content.
     */
    @McpTool(name = "get_card",
            description = "Get one of the connected user's cards by id, including its next review date.")
    public String getCard(
            @McpToolParam(description = "ID of the card to fetch", required = true) Long cardId) {

        Long userId = support.requireUserId();
        return support.serialize(cardService.getById(cardId, userId));
    }

    /**
     * Lists all cards of one of the token owner's decks with the same keyset scheme as the REST API
     * ({@code nextReviewDate ASC, id ASC} tiebreaker — due cards first). To fetch the next page,
     * pass back {@code lastId} and {@code cursorValue} from {@code pagination}.
     */
    @McpTool(name = "list_cards",
            description = "List all cards in one of the connected user's decks with keyset pagination, "
                    + "sorted by next review date (due cards first). "
                    + "To get the next page, pass pagination.lastId and pagination.cursorValue from the previous call.")
    public String listCards(
            @McpToolParam(description = "ID of the deck whose cards to list", required = true) Long deckId,
            @McpToolParam(description = "Cards per page, 1-100 (default 15)", required = false) Integer pageSize,
            @McpToolParam(description = "ID of the last card from the previous page", required = false) Long lastId,
            @McpToolParam(description = "nextReviewDate of the last card from the previous page, ISO-8601 instant", required = false)
            String cursorValue) {

        Long userId = support.requireUserId();
        Instant cursor = support.parseCursor(cursorValue);

        Window<CardResponse> window = cardService.getByDeck(deckId, userId,
                CursorPaginationRequest.forCards(lastId, cursor, pageSize, null));

        List<CardResponse> cards = window.stream().toList();
        CardResponse last = cards.isEmpty() ? null : cards.get(cards.size() - 1);
        CardPage page = new CardPage(
                cards,
                new McpToolSupport.Pagination(support.hasNext(window, last), last == null ? null : last.id(),
                        last == null ? null : last.nextReviewDate()));

        return support.serialize(page);
    }

    /**
     * Updates front and/or back of one of the token owner's cards. Passing both nulls returns the
     * card unchanged; changing the front to an existing one in the deck surfaces the REST conflict
     * as error content. A foreign or missing card produce the same generic "Card not found".
     */
    @McpTool(name = "update_card",
            description = "Update the front and/or back of one of the connected user's cards. "
                    + "Pass only the fields to change; the others are left as is. Returns the updated card.")
    public String updateCard(
            @McpToolParam(description = "ID of the card to update", required = true) Long cardId,
            @McpToolParam(description = "New front text, at most 255 characters", required = false) String front,
            @McpToolParam(description = "New back text, at most 5000 characters", required = false) String back) {

        Long userId = support.requireUserId();
        PatchCardRequest request = new PatchCardRequest(front, back);
        support.validate(request);
        return support.serialize(cardService.patch(cardId, userId, request));
    }

    /**
     * Deletes one of the token owner's cards. The deck's pending flag is recomputed by
     * {@link CardService#delete}, the same path the REST endpoint takes. A foreign or missing card
     * produce the same generic "Card not found" error content.
     */
    @McpTool(name = "delete_card",
            description = "Permanently delete one of the connected user's cards. Its review history is preserved.")
    public String deleteCard(
            @McpToolParam(description = "ID of the card to delete", required = true) Long cardId) {

        Long userId = support.requireUserId();
        cardService.delete(cardId, userId);
        return support.serialize(new DeletedCard(cardId));
    }

    /**
     * Tool-facing shape of one card in a bulk creation. No bean-validation constraints on
     * purpose (see the class javadoc): the MCP SDK validates inputs against the generated schema
     * before the tool runs, and per-card invalidity must be skipped by {@code CardService},
     * not fail the whole call. Fields carry Swagger descriptions only.
     */
    record CardInput(
            @Schema(description = "Front side text (question/prompt), at most 255 characters")
            String front,

            @Schema(description = "Back side text (answer), at most 5000 characters")
            String back
    ) {
    }

    record DeletedCard(boolean deleted, Long cardId) {
        DeletedCard(Long cardId) {
            this(true, cardId);
        }
    }

    record CardPage(List<CardResponse> cards, McpToolSupport.Pagination pagination) {
    }
}
