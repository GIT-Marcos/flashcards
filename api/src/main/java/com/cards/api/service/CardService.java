package com.cards.api.service;

import com.cards.api.dto.request.CreateCardRequest;
import com.cards.api.dto.request.CursorPaginationRequest;
import com.cards.api.dto.request.PatchCardRequest;
import com.cards.api.dto.response.CardBulkCreateResponse;
import com.cards.api.dto.response.CardResponse;
import com.cards.api.entity.Card;
import com.cards.api.entity.Deck;
import com.cards.api.exception.ResourceNotFoundException;
import com.cards.api.exception.domain.DuplicatedCardException;
import com.cards.api.mapper.CardMapper;
import com.cards.api.repo.CardRepository;
import com.cards.api.repo.DeckRepository;
import com.cards.api.specification.CardSpecifications;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Window;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class CardService {

    /** Upper bound of a single bulk creation call (the agent flow). */
    public static final int MAX_BULK_CARDS = 50;

    private final CardRepository cardRepo;
    private final DeckRepository deckRepo;
    private final CardMapper cardMapper;
    private final Clock clock;
    private final Validator validator;

    public CardService(CardRepository cardRepo, DeckRepository deckRepo, CardMapper cardMapper, Clock clock,
                       Validator validator) {
        this.cardRepo = cardRepo;
        this.deckRepo = deckRepo;
        this.cardMapper = cardMapper;
        this.clock = clock;
        this.validator = validator;
    }

    @Transactional
    public CardResponse create(Long deckId, Long authUserId, CreateCardRequest request) {
        Deck managedDeck = deckRepo.findByIdAndUserId(deckId, authUserId)
            .orElseThrow(() -> new ResourceNotFoundException("That deck does not exist."));

        if (cardRepo.existsByFrontIgnoreCaseAndDeckId(request.front(), deckId))
            throw new DuplicatedCardException(request.front());

        try {
            return persist(managedDeck, request);
        } catch (DataIntegrityViolationException ex) {
            throw new DuplicatedCardException(request.front());
        }
    }

    /**
     * Creates 1 to {@value #MAX_BULK_CARDS} cards in one call — the agent-friendly bulk flow
     * (MCP, ADR-0006), mirroring the retired AI generator behavior: cards that fail the same
     * bean validation the REST API applies (front ≤255, back ≤5000) or duplicate an existing
     * front (case-insensitive) are skipped instead of failing the whole call, and both counts
     * are reported. The deck must belong to the user; otherwise the generic "Deck not found"
     * is thrown, so a foreign deck is indistinguishable from a missing one.
     * <p>
     * The duplicate contract is the in-memory pre-check: one preload of the deck's fronts plus
     * the batch seen so far, which makes both pre-existing and in-batch duplicates deterministic
     * regardless of Hibernate flush timing. A concurrent insert that slips past that pre-check
     * hits the DB unique index on (deck_id, LOWER(front)); on PostgreSQL that error aborts the
     * whole transaction, so per-item skip is impossible — the call fails atomically (no partial
     * batch is kept) with a retry-oriented message, and the DB index stays as the last guard.
     */
    @Transactional
    public CardBulkCreateResponse createBulk(Long deckId, Long authUserId, List<CreateCardRequest> requests) {
        if (requests == null || requests.isEmpty() || requests.size() > MAX_BULK_CARDS) {
            throw new IllegalArgumentException(
                "cards must contain between 1 and " + MAX_BULK_CARDS + " cards");
        }

        Deck managedDeck = deckRepo.findByIdAndUserId(deckId, authUserId)
            .orElseThrow(() -> new ResourceNotFoundException("Deck not found"));

        Set<String> takenFronts = cardRepo.findFrontsByDeckId(deckId).stream()
            .map(front -> front.toLowerCase(Locale.ROOT))
            .collect(Collectors.toSet());

        List<CardResponse> created = new ArrayList<>();
        int skippedCount = 0;

        try {
            for (CreateCardRequest request : requests) {
                if (!validator.validate(request).isEmpty()) {
                    skippedCount++;
                    continue;
                }
                if (!takenFronts.add(request.front().toLowerCase(Locale.ROOT))) {
                    skippedCount++;
                    continue;
                }
                created.add(persist(managedDeck, request));
            }
        } catch (DataIntegrityViolationException ex) {
            throw new IllegalStateException(
                "A concurrent change made one of these fronts a duplicate; retry the call. "
                    + "No cards from this batch were kept.", ex);
        }

        return new CardBulkCreateResponse(created, created.size(), skippedCount);
    }

    /** Shared creation path of {@link #create} and {@link #createBulk}: mapper + save + pending flag + response. */
    private CardResponse persist(Deck managedDeck, CreateCardRequest request) {
        Card toPersist = cardMapper.toEntity(managedDeck, request, Instant.now(clock));
        toPersist = cardRepo.save(toPersist);
        managedDeck.setHasPendingCards(true);
        return cardMapper.toResponse(toPersist);
    }

    @Transactional
    public CardResponse patch(Long cardId, Long authUserId, PatchCardRequest request) {
        Card toPatch = cardRepo.findByIdAndDeck_User_Id(cardId, authUserId)
            .orElseThrow(() -> new ResourceNotFoundException("Card not found"));

        if (request.front() == null && request.back() == null) {
            return cardMapper.toResponse(toPatch);
        }

        if (request.front() != null && !request.front().equals(toPatch.getFront())) {
            if (cardRepo.existsByFrontIgnoreCaseAndDeckId(request.front(), toPatch.getDeck().getId())) {
                throw new DuplicatedCardException(request.front());
            }
        }

        try {
            toPatch = cardMapper.patchEntity(toPatch, request);
            toPatch = cardRepo.save(toPatch);
            return cardMapper.toResponse(toPatch);
        } catch (DataIntegrityViolationException ex) {
            throw new DuplicatedCardException(request.front());
        }
    }

    @Transactional
    public void delete(Long cardId, Long userId) {
        Card toDelete = cardRepo.findByIdAndDeck_User_Id(cardId, userId)
            .orElseThrow(() -> new ResourceNotFoundException("Card not found"));

        Deck deck = toDelete.getDeck();
        cardRepo.delete(toDelete);

        if (!cardRepo.existsByDeckIdAndNextReviewDateBefore(deck.getId(), Instant.now(clock))) {
            deck.setHasPendingCards(false);
        }
    }

    /** LECTURA */

    public CardResponse getById(Long cardId, Long authUserId) {
        return cardRepo.findByIdAndDeck_User_Id(cardId, authUserId)
            .map(cardMapper::toResponse)
            .orElseThrow(() -> new ResourceNotFoundException("Card not found"));
    }

    public Window<CardResponse> getPendingByDeck(Long deckId, Long authUserId, CursorPaginationRequest req) {
        verifyDeckAndOwner(deckId, authUserId);

        CursorPaginationRequest pagination = CursorPaginationRequest.forCards(
            req.lastId(), req.cursorValue(), req.pageSize(), req.direction());

        Instant now = Instant.now(clock);
        Specification<Card> spec = CardSpecifications.hasDeckAndIsPending(deckId, now);

        Window<Card> cardWindow = cardRepo.findBy(spec, query -> query
            .limit(pagination.pageSize())
            .sortBy(pagination.toSort())
            .scroll(pagination.toScrollPosition())
        );

        return cardWindow.map(cardMapper::toResponse);
    }

    public Window<CardResponse> getByDeck(Long deckId, Long authUserId, CursorPaginationRequest req) {
        verifyDeckAndOwner(deckId, authUserId);

        CursorPaginationRequest pagination = CursorPaginationRequest.forCards(
            req.lastId(), req.cursorValue(), req.pageSize(), req.direction());

        Specification<Card> spec = CardSpecifications.hasDeck(deckId);

        Window<Card> cardWindow = cardRepo.findBy(spec, query -> query
            .limit(pagination.pageSize())
            .sortBy(pagination.toSort())
            .scroll(pagination.toScrollPosition())
        );

        return cardWindow.map(cardMapper::toResponse);
    }

    private void verifyDeckAndOwner(Long deckId, Long authUserId) {
        if (!deckRepo.existsByIdAndUserId(deckId, authUserId))
            throw new ResourceNotFoundException("Deck not found");
    }
}
