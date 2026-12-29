package com.cards.api.integration.mcp;

import com.cards.api.dto.response.AgentTokenCreatedResponse;
import com.cards.api.dto.SecurityUser;
import com.cards.api.entity.Card;
import com.cards.api.entity.Deck;
import com.cards.api.entity.User;
import com.cards.api.infraestructure.mother.CardMother;
import com.cards.api.infraestructure.mother.DeckMother;
import com.cards.api.infraestructure.mother.UserMother;
import com.cards.api.repo.CardRepository;
import com.cards.api.repo.DeckRepository;
import com.cards.api.repo.UserRepository;
import com.cards.api.service.AgentTokenService;
import com.cards.api.service.JwtService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import com.cards.api.integration.TestcontainersConfig;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.DefaultTransactionDefinition;

import static org.awaitility.Awaitility.await;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "spring.profiles.active=dev",
                "application.security.jwt.secret-key=MDEyMzQ1Njc4OTAxMjM0NTY3ODkwMTIzNDU2Nzg5MDE=",
                "application.security.jwt.expiration=900000",
                "application.security.jwt.refresh-token.expiration=604800000",
                "application.notifications.send-at-hour=9",
                "application.notifications.threshold-hours=20",
                "application.notifications.cron=0 0 0 * * *",
                "application.notifications.app-url=http://localhost:5173",
                "application.notifications.from-address=notificaciones@flashcards.app",
                "application.notifications.from-name=Flashcards App",
                "application.notifications.unsubscribe-token-expiration=2592000000",
                "application.notifications.api-url=http://localhost:8080",
                "application.security.secure-cookie=false",
                "application.security.same-site=Strict",
                "maileroo.api-key=mcp-test-api-key",
                "maileroo.webhook-secret=mcp-test-webhook-secret",
                "rate-limiter.auth.login.capacity=100",
                "rate-limiter.auth.login.refill-tokens=100",
                "rate-limiter.auth.login.refill-period=1s",
                "MCP_RATE_LIMIT_PER_MINUTE=5",
                "application.security.verification-token-expiration=86400000",
                "application.security.reset-token-expiration=900000"
        }
)
@Import(TestcontainersConfig.class)
@DisplayName("MCP seam: real SDK client against /mcp with Agent Token auth")
class McpServerIntegrationTest {

    private static final AtomicLong SEQ = new AtomicLong(System.currentTimeMillis());

    @LocalServerPort
    private int port;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private DeckRepository deckRepository;

    @Autowired
    private CardRepository cardRepository;

    @Autowired
    private AgentTokenService agentTokenService;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private ObjectMapper objectMapper;

    private final HttpClient rawHttp = HttpClient.newHttpClient();
    private final List<McpSyncClient> openClients = new java.util.ArrayList<>();

    @BeforeEach
    void cleanState() {
        deckRepository.deleteAll();
        userRepository.deleteAll();
    }

    @AfterEach
    void closeClients() {
        openClients.forEach(McpSyncClient::close);
        openClients.clear();
    }

    // ======================== FIXTURES ========================

    private record Agent(User user, String token) {
    }

    private Agent newAgent(String name) {
        User user = userRepository.save(UserMother.createMinimal(
                UserMother.uniqueUsername(name, SEQ.incrementAndGet()),
                UserMother.uniqueEmail(name, SEQ.incrementAndGet())));
        AgentTokenCreatedResponse created =
                agentTokenService.create(user.getId(), name + " agent");
        return new Agent(user, created.token());
    }

    private Deck newDeck(Agent owner, String name) {
        return deckRepository.save(DeckMother.createWithUser(owner.user(), name));
    }

    private Deck newDeckAt(Agent owner, String name, Instant createdAt) {
        return deckRepository.save(DeckMother.createWithDate(owner.user(), name, createdAt));
    }

    private McpSyncClient connect(String bearerToken) {
        HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport
                .builder("http://localhost:" + port)
                .endpoint("/mcp")
                .httpRequestCustomizer((builder, method, uri, body, context) -> {
                    if (bearerToken != null) {
                        builder.header("Authorization", "Bearer " + bearerToken);
                    }
                })
                .build();
        McpSyncClient client = McpClient.sync(transport)
                .requestTimeout(Duration.ofSeconds(30))
                .clientInfo(new McpSchema.Implementation("flashcards-mcp-it", "1.0.0"))
                .build();
        openClients.add(client);
        return client;
    }

    private String callToolJson(McpSyncClient client, String toolName, Map<String, Object> args) {
        McpSchema.CallToolResult result = client.callTool(new McpSchema.CallToolRequest(toolName, args));
        assertThat(result.isError())
                .as("tool call error content: " + textContentOf(result))
                .isFalse();
        return textContentOf(result);
    }

    private String textContentOf(McpSchema.CallToolResult result) {
        return result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(McpSchema.TextContent.class::cast)
                .map(McpSchema.TextContent::text)
                .collect(Collectors.joining("\n"));
    }

    private JsonNode jsonOf(String payload) throws Exception {
        return objectMapper.readTree(payload);
    }

    private HttpResponse<String> rawGet(String pathWithQuery, String authorizationHeader) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                URI.create("http://localhost:" + port + pathWithQuery)).GET();
        if (authorizationHeader != null) {
            builder.header("Authorization", authorizationHeader);
        }
        return rawHttp.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static SecurityUser securityUserOf(User user) {
        return new SecurityUser(user.getId(), user.getUsername(), user.getEmail(), "hash", "UTC",
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
    }

    private static List<String> deckNamesOf(JsonNode payload) {
        List<String> names = new java.util.ArrayList<>();
        payload.get("decks").forEach(d -> names.add(d.get("name").asText()));
        return names;
    }

    /**
     * Calls a deck tool on a foreign deck id and on a missing one, asserting both yield error
     * content with the same generic "Deck not found" message (no existence leak).
     */
    private void assertGenericNotFound(McpSyncClient client, String toolName, long foreignDeckId,
                                       Map<String, Object> extraArgs) {
        Map<String, Object> foreignArgs = new HashMap<>(extraArgs);
        foreignArgs.put("deckId", foreignDeckId);
        McpSchema.CallToolResult foreign = client.callTool(new McpSchema.CallToolRequest(toolName, foreignArgs));
        assertThat(foreign.isError()).isTrue();

        Map<String, Object> missingArgs = new HashMap<>(extraArgs);
        missingArgs.put("deckId", foreignDeckId + 99999);
        McpSchema.CallToolResult missing = client.callTool(new McpSchema.CallToolRequest(toolName, missingArgs));
        assertThat(missing.isError()).isTrue();

        assertThat(textContentOf(foreign)).contains("Deck not found");
        assertThat(textContentOf(missing)).isEqualTo(textContentOf(foreign));
    }

    // ======================== HANDSHAKE ========================

    @Nested
    @DisplayName("Handshake")
    class Handshake {

        @Test
        @DisplayName("a real MCP client connects with an Agent Token and gets server info")
        void initializeSucceedsWithAgentToken() {
            Agent agent = newAgent("handshake");

            McpSyncClient client = connect(agent.token());
            McpSchema.InitializeResult result = client.initialize();

            assertThat(client.isInitialized()).isTrue();
            assertThat(result.serverInfo().name()).isEqualTo("flashcards-mcp");
            assertThat(result.instructions()).isNotBlank();
        }

        @Test
        @DisplayName("server exposes tools capability only (no resources, prompts or completions)")
        void serverExposesToolsOnly() {
            Agent agent = newAgent("capabilities");

            McpSyncClient client = connect(agent.token());
            McpSchema.InitializeResult result = client.initialize();

            McpSchema.ServerCapabilities capabilities = result.capabilities();
            assertThat(capabilities.tools()).isNotNull();
            assertThat(capabilities.resources()).isNull();
            assertThat(capabilities.prompts()).isNull();
            assertThat(capabilities.completions()).isNull();
        }
    }

    // ======================== TOOLS/LIST ========================

    @Nested
    @DisplayName("tools/list")
    class ToolsList {

        @Test
        @DisplayName("list_decks is discoverable with its pagination params")
        void listsListDecksTool() throws Exception {
            Agent agent = newAgent("tools");

            McpSyncClient client = connect(agent.token());
            client.initialize();
            McpSchema.ListToolsResult tools = client.listTools();

            List<String> names = tools.tools().stream().map(McpSchema.Tool::name).toList();
            assertThat(names).contains("list_decks");

            McpSchema.Tool listDecks = tools.tools().stream()
                    .filter(t -> t.name().equals("list_decks")).findFirst().orElseThrow();
            assertThat(listDecks.description()).isNotBlank();
            String schema = jsonOf(objectMapper.writeValueAsString(listDecks.inputSchema())).toString();
            assertThat(schema)
                    .contains("pageSize")
                    .contains("lastId")
                    .contains("cursorValue");

            assertThat(names).contains("create_deck", "update_deck", "delete_deck");
        }

        @Test
        @DisplayName("card tools are discoverable; create_cards exposes a cards array of front/back objects")
        void listsCardTools() throws Exception {
            Agent agent = newAgent("tools-cards");

            McpSyncClient client = connect(agent.token());
            client.initialize();
            McpSchema.ListToolsResult tools = client.listTools();

            List<String> names = tools.tools().stream().map(McpSchema.Tool::name).toList();
            assertThat(names).contains("create_cards", "get_card", "list_cards", "update_card", "delete_card");

            McpSchema.Tool createCards = tools.tools().stream()
                    .filter(t -> t.name().equals("create_cards")).findFirst().orElseThrow();
            assertThat(createCards.description()).isNotBlank();
            String schema = jsonOf(objectMapper.writeValueAsString(createCards.inputSchema())).toString();
            assertThat(schema)
                    .contains("deckId")
                    .contains("cards")
                    .contains("front")
                    .contains("back");
        }
    }

    // ======================== TOOL CALL OK ========================

    @Nested
    @DisplayName("list_decks tool call")
    class ListDecks {

        @Test
        @DisplayName("returns only the token owner's decks, never another user's")
        void returnsOnlyOwnersDecks() throws Exception {
            Agent alice = newAgent("alice");
            Agent mallory = newAgent("mallory");
            newDeck(alice, "Alice Biology");
            newDeck(alice, "Alice Spanish");
            newDeck(mallory, "Mallory Secret");

            McpSyncClient client = connect(alice.token());
            client.initialize();
            JsonNode payload = jsonOf(callToolJson(client, "list_decks", Map.of()));

            assertThat(payload.get("decks").isArray()).isTrue();
            assertThat(deckNamesOf(payload)).containsExactly("Alice Biology", "Alice Spanish");
        }

        @Test
        @DisplayName("malformed cursorValue surfaces as helpful error content, not a raw stack message")
        void malformedCursorGivesHelpfulError() {
            Agent agent = newAgent("badcursor");

            McpSyncClient client = connect(agent.token());
            client.initialize();
            McpSchema.CallToolResult result = client.callTool(new McpSchema.CallToolRequest("list_decks",
                    Map.of("cursorValue", "not-an-instant")));

            assertThat(result.isError()).isTrue();
            assertThat(textContentOf(result)).contains("ISO-8601");
        }

        @Test
        @DisplayName("paginates with the keyset scheme (pageSize, lastId, cursorValue)")
        void paginatesWithKeysetScheme() throws Exception {
            Agent agent = newAgent("paginator");
            Instant base = Instant.now();
            newDeckAt(agent, "Deck 1", base.minusSeconds(30));
            newDeckAt(agent, "Deck 2", base.minusSeconds(20));
            newDeckAt(agent, "Deck 3", base.minusSeconds(10));

            McpSyncClient client = connect(agent.token());
            client.initialize();

            JsonNode page1 = jsonOf(callToolJson(client, "list_decks", Map.of("pageSize", 2)));
            assertThat(page1.get("decks").size()).isEqualTo(2);
            JsonNode pagination = page1.get("pagination");
            assertThat(pagination.get("hasNext").asBoolean()).isTrue();
            long lastId = pagination.get("lastId").asLong();
            String cursorValue = pagination.get("cursorValue").asText();
            assertThat(lastId).isPositive();
            assertThat(cursorValue).isNotBlank();

            Map<String, Object> secondCall = new HashMap<>();
            secondCall.put("pageSize", 2);
            secondCall.put("lastId", lastId);
            secondCall.put("cursorValue", cursorValue);
            JsonNode page2 = jsonOf(callToolJson(client, "list_decks", secondCall));

            assertThat(deckNamesOf(page2)).containsExactly("Deck 3");
            assertThat(page2.get("pagination").get("hasNext").asBoolean()).isFalse();
        }
    }

    // ======================== CREATE DECK ========================

    @Nested
    @DisplayName("create_deck tool call")
    class CreateDeck {

        @Test
        @DisplayName("creates the token owner's deck and returns its id")
        void createsDeckAndReturnsId() throws Exception {
            Agent agent = newAgent("creator");

            McpSyncClient client = connect(agent.token());
            client.initialize();
            JsonNode payload = jsonOf(callToolJson(client, "create_deck", Map.of("name", "MCP Created Deck")));

            assertThat(payload.get("id").asLong()).isPositive();
            assertThat(payload.get("name").asText()).isEqualTo("MCP Created Deck");

            JsonNode listing = jsonOf(callToolJson(client, "list_decks", Map.of()));
            assertThat(deckNamesOf(listing)).containsExactly("MCP Created Deck");
        }

        @Test
        @DisplayName("name longer than 100 characters fails with the same validation as REST")
        void rejectsNameLongerThan100Characters() {
            Agent agent = newAgent("toolong");

            McpSyncClient client = connect(agent.token());
            client.initialize();
            McpSchema.CallToolResult result = client.callTool(new McpSchema.CallToolRequest("create_deck",
                    Map.of("name", "x".repeat(101))));

            assertThat(result.isError()).isTrue();
            assertThat(textContentOf(result)).contains("100");
        }

        @Test
        @DisplayName("duplicate name for the same user surfaces the REST conflict as error content")
        void duplicateNameSurfacesAsErrorContent() throws Exception {
            Agent agent = newAgent("duplicator");
            newDeck(agent, "Already There");

            McpSyncClient client = connect(agent.token());
            client.initialize();
            McpSchema.CallToolResult result = client.callTool(new McpSchema.CallToolRequest("create_deck",
                    Map.of("name", "Already There")));

            assertThat(result.isError()).isTrue();
            assertThat(textContentOf(result)).contains("already exists");
        }
    }

    // ======================== UPDATE DECK ========================

    @Nested
    @DisplayName("update_deck tool call")
    class UpdateDeck {

        @Test
        @DisplayName("renames the token owner's deck")
        void renamesOwnDeck() throws Exception {
            Agent agent = newAgent("renamer");
            Deck deck = newDeck(agent, "Old Name");

            McpSyncClient client = connect(agent.token());
            client.initialize();
            JsonNode payload = jsonOf(callToolJson(client, "update_deck",
                    Map.of("deckId", deck.getId(), "name", "New Name")));

            assertThat(payload.get("id").asLong()).isEqualTo(deck.getId());
            assertThat(payload.get("name").asText()).isEqualTo("New Name");

            JsonNode listing = jsonOf(callToolJson(client, "list_decks", Map.of()));
            assertThat(deckNamesOf(listing)).containsExactly("New Name");
        }

        @Test
        @DisplayName("a foreign deck and a missing deck are indistinguishable (generic not found)")
        void foreignAndMissingDecksAreGenericNotFound() throws Exception {
            Agent alice = newAgent("updater");
            Agent mallory = newAgent("updater-victim");
            Deck malloryDeck = newDeck(mallory, "Mallory Private");

            McpSyncClient client = connect(alice.token());
            client.initialize();
            assertGenericNotFound(client, "update_deck", malloryDeck.getId(), Map.of("name", "Hijacked"));

            McpSyncClient malloryClient = connect(mallory.token());
            malloryClient.initialize();
            JsonNode listing = jsonOf(callToolJson(malloryClient, "list_decks", Map.of()));
            assertThat(deckNamesOf(listing)).containsExactly("Mallory Private");
        }
    }

    // ======================== DELETE DECK ========================

    @Nested
    @DisplayName("delete_deck tool call")
    class DeleteDeck {

        @Test
        @DisplayName("deletes the token owner's deck and its cards in cascade")
        void deletesOwnDeckAndCardsInCascade() throws Exception {
            Agent agent = newAgent("deleter");
            Deck deck = newDeck(agent, "Doomed Deck");
            cardRepository.save(CardMother.createNew(deck, "front one", "back one"));
            cardRepository.save(CardMother.createNew(deck, "front two", "back two"));

            McpSyncClient client = connect(agent.token());
            client.initialize();
            callToolJson(client, "delete_deck", Map.of("deckId", deck.getId()));

            JsonNode listing = jsonOf(callToolJson(client, "list_decks", Map.of()));
            assertThat(listing.get("decks").size()).isZero();
            assertThat(cardRepository.findAllByDeckId(deck.getId())).isEmpty();
        }

        @Test
        @DisplayName("a foreign deck and a missing deck are indistinguishable (generic not found)")
        void foreignAndMissingDecksAreGenericNotFound() throws Exception {
            Agent alice = newAgent("deck-eraser");
            Agent mallory = newAgent("deck-victim");
            Deck malloryDeck = newDeck(mallory, "Mallory Precious");

            McpSyncClient aliceClient = connect(alice.token());
            aliceClient.initialize();
            assertGenericNotFound(aliceClient, "delete_deck", malloryDeck.getId(), Map.of());

            McpSyncClient malloryClient = connect(mallory.token());
            malloryClient.initialize();
            JsonNode listing = jsonOf(callToolJson(malloryClient, "list_decks", Map.of()));
            assertThat(deckNamesOf(listing)).containsExactly("Mallory Precious");
        }
    }

    // ======================== CREATE CARDS (BULK) ========================

    @Nested
    @DisplayName("create_cards tool call (bulk 1-50)")
    class CreateCards {

        private Map<String, Object> card(String front, String back) {
            return Map.of("front", front, "back", back);
        }

        private static List<String> createdFrontsOf(JsonNode payload) {
            List<String> fronts = new java.util.ArrayList<>();
            payload.get("created").forEach(c -> fronts.add(c.get("front").asText()));
            return fronts;
        }

        @Test
        @DisplayName("creates several cards in one call and returns them with ids")
        void createsSeveralCardsInOneCall() throws Exception {
            Agent agent = newAgent("bulk-creator");
            Deck deck = newDeck(agent, "PDF Chapter 1");

            McpSyncClient client = connect(agent.token());
            client.initialize();
            JsonNode payload = jsonOf(callToolJson(client, "create_cards", Map.of(
                    "deckId", deck.getId(),
                    "cards", List.of(
                            card("¿Qué es SM-2?", "Un algoritmo de repetición espaciada"),
                            card("¿Qué es un Agent Token?", "Credencial opaca del agente IA")))));

            assertThat(payload.get("createdCount").asInt()).isEqualTo(2);
            assertThat(payload.get("skippedCount").asInt()).isZero();
            assertThat(createdFrontsOf(payload)).containsExactly(
                    "¿Qué es SM-2?", "¿Qué es un Agent Token?");
            assertThat(payload.get("created").get(0).get("id").asLong()).isPositive();
            assertThat(cardRepository.findAllByDeckId(deck.getId())).hasSize(2);
        }

        @Test
        @DisplayName("accepts the lower bound of exactly 1 card")
        void acceptsSingleCard() throws Exception {
            Agent agent = newAgent("bulk-one");
            Deck deck = newDeck(agent, "Single Card Deck");

            McpSyncClient client = connect(agent.token());
            client.initialize();
            JsonNode payload = jsonOf(callToolJson(client, "create_cards", Map.of(
                    "deckId", deck.getId(),
                    "cards", List.of(card("única", "the only card")))));

            assertThat(payload.get("createdCount").asInt()).isEqualTo(1);
            assertThat(payload.get("skippedCount").asInt()).isZero();
            assertThat(createdFrontsOf(payload)).containsExactly("única");
        }

        @Test
        @DisplayName("accepts the upper bound of 50 cards")
        void acceptsFiftyCards() throws Exception {
            Agent agent = newAgent("bulk-50");
            Deck deck = newDeck(agent, "Big Deck");

            List<Map<String, Object>> cards = new java.util.ArrayList<>();
            for (int i = 1; i <= 50; i++) {
                cards.add(card("Front " + i, "Back " + i));
            }

            McpSyncClient client = connect(agent.token());
            client.initialize();
            JsonNode payload = jsonOf(callToolJson(client, "create_cards", Map.of(
                    "deckId", deck.getId(), "cards", cards)));

            assertThat(payload.get("createdCount").asInt()).isEqualTo(50);
            assertThat(payload.get("skippedCount").asInt()).isZero();
            assertThat(cardRepository.findAllByDeckId(deck.getId())).hasSize(50);
        }

        @Test
        @DisplayName("an empty cards array fails with a clear error")
        void rejectsEmptyArray() throws Exception {
            Agent agent = newAgent("bulk-empty");
            Deck deck = newDeck(agent, "Empty Try");

            McpSyncClient client = connect(agent.token());
            client.initialize();
            McpSchema.CallToolResult result = client.callTool(new McpSchema.CallToolRequest("create_cards",
                    Map.of("deckId", deck.getId(), "cards", List.of())));

            assertThat(result.isError()).isTrue();
            assertThat(textContentOf(result)).contains("between 1 and 50");
        }

        @Test
        @DisplayName("more than 50 cards fails with a clear error")
        void rejectsMoreThanFifty() throws Exception {
            Agent agent = newAgent("bulk-51");
            Deck deck = newDeck(agent, "Greedy Deck");

            List<Map<String, Object>> cards = new java.util.ArrayList<>();
            for (int i = 1; i <= 51; i++) {
                cards.add(card("Front " + i, "Back " + i));
            }

            McpSyncClient client = connect(agent.token());
            client.initialize();
            McpSchema.CallToolResult result = client.callTool(new McpSchema.CallToolRequest("create_cards",
                    Map.of("deckId", deck.getId(), "cards", cards)));

            assertThat(result.isError()).isTrue();
            assertThat(textContentOf(result)).contains("between 1 and 50");
            assertThat(cardRepository.findAllByDeckId(deck.getId())).isEmpty();
        }

        @Test
        @DisplayName("invalid cards are skipped and reported, valid ones are still created")
        void skipsInvalidCardsAndReportsCount() throws Exception {
            Agent agent = newAgent("bulk-mixed");
            Deck deck = newDeck(agent, "Mixed Deck");
            cardRepository.save(CardMother.createNew(deck, "already there", "existing"));

            McpSyncClient client = connect(agent.token());
            client.initialize();
            JsonNode payload = jsonOf(callToolJson(client, "create_cards", Map.of(
                    "deckId", deck.getId(),
                    "cards", List.of(
                            card("¿Qué es SM-2?", "Algoritmo de repetición espaciada"),
                            card("   ", "blank front"),
                            card("x".repeat(256), "front too long"),
                            card("already there", "duplicate of existing front"),
                            card("front ok", "x".repeat(5001))))));

            assertThat(payload.get("createdCount").asInt()).isEqualTo(1);
            assertThat(payload.get("skippedCount").asInt()).isEqualTo(4);
            assertThat(createdFrontsOf(payload)).containsExactly("¿Qué es SM-2?");
            assertThat(cardRepository.findAllByDeckId(deck.getId())).hasSize(2);
        }

        @Test
        @DisplayName("a front duplicated within the batch is skipped (the first insert counts)")
        void skipsInBatchDuplicate() throws Exception {
            Agent agent = newAgent("bulk-twice");
            Deck deck = newDeck(agent, "Twice Deck");

            McpSyncClient client = connect(agent.token());
            client.initialize();
            JsonNode payload = jsonOf(callToolJson(client, "create_cards", Map.of(
                    "deckId", deck.getId(),
                    "cards", List.of(
                            card("same front", "first"),
                            card("same front", "second")))));

            assertThat(payload.get("createdCount").asInt()).isEqualTo(1);
            assertThat(payload.get("skippedCount").asInt()).isEqualTo(1);
            assertThat(createdFrontsOf(payload)).containsExactly("same front");
        }

        @Test
        @DisplayName("a foreign deck and a missing deck are indistinguishable (generic Deck not found)")
        void foreignAndMissingDecksAreGenericNotFound() throws Exception {
            Agent alice = newAgent("bulk-foreign");
            Agent mallory = newAgent("bulk-victim");
            Deck malloryDeck = newDeck(mallory, "Mallory Private");

            McpSyncClient client = connect(alice.token());
            client.initialize();

            Map<String, Object> foreignArgs = Map.of("deckId", malloryDeck.getId(),
                    "cards", List.of(card("hola", "hello")));
            McpSchema.CallToolResult foreign = client.callTool(new McpSchema.CallToolRequest("create_cards", foreignArgs));
            assertThat(foreign.isError()).isTrue();

            Map<String, Object> missingArgs = Map.of("deckId", malloryDeck.getId() + 99999,
                    "cards", List.of(card("hola", "hello")));
            McpSchema.CallToolResult missing = client.callTool(new McpSchema.CallToolRequest("create_cards", missingArgs));
            assertThat(missing.isError()).isTrue();

            assertThat(textContentOf(foreign)).contains("Deck not found");
            assertThat(textContentOf(missing)).isEqualTo(textContentOf(foreign));
            assertThat(cardRepository.findAllByDeckId(malloryDeck.getId())).isEmpty();
        }
    }

    // ======================== CREATE CARDS RACE (real DB unique index) ========================

    @Nested
    @DisplayName("create_cards vs a concurrent duplicate front (the real unique index)")
    class CreateCardsRace {

        private static final String RACED_FRONT = "raced front";

        @Autowired
        private JdbcTemplate jdbcTemplate;

        @Autowired
        private PlatformTransactionManager txManager;

        /**
         * The in-memory pre-check (one preload of the deck's fronts) can never see a card whose
         * INSERT is still uncommitted in another transaction, so this exercises the only line of
         * defense left: the real DB unique index on (deck_id, LOWER(front)). A held uncommitted
         * INSERT on a separate connection is a deterministic barrier: the bulk call's INSERT of the
         * same front blocks on it until the holder commits, and only then does the index fire.
         * The promised behavior is an atomic failure with a clear retry-oriented message — no
         * partial batch, no pretend skip.
         */
        @Test
        @DisplayName("a concurrent duplicate fails the whole call atomically with a clear retry message")
        void concurrentDuplicateFailsAtomicallyWithClearRetryMessage() throws Exception {
            Agent agent = newAgent("race");
            Deck deck = newDeck(agent, "Race Deck");

            ExecutorService holderExecutor = Executors.newSingleThreadExecutor();
            CountDownLatch insertExecuted = new CountDownLatch(1);
            CountDownLatch releaseHolder = new CountDownLatch(1);
            AtomicReference<Throwable> holderError = new AtomicReference<>();

            try {
                Future<Boolean> holder = holderExecutor.submit(() -> {
                    TransactionStatus status = txManager.getTransaction(new DefaultTransactionDefinition());
                    try {
                        Deck managed = deckRepository.findById(deck.getId()).orElseThrow();
                        cardRepository.save(CardMother.createNew(managed, RACED_FRONT, "held uncommitted by the test"));
                    } catch (Throwable t) {
                        txManager.rollback(status);
                        holderError.set(t);
                        insertExecuted.countDown();
                        return false;
                    }
                    insertExecuted.countDown();
                    if (!releaseHolder.await(15, TimeUnit.SECONDS)) {
                        txManager.rollback(status);
                        return false;
                    }
                    try {
                        txManager.commit(status);
                        return true;
                    } catch (Throwable t) {
                        holderError.set(t);
                        try {
                            txManager.rollback(status);
                        } catch (Throwable ignored) {
                        }
                        return false;
                    }
                });

                assertThat(insertExecuted.await(10, TimeUnit.SECONDS)).isTrue();
                assertThat(holderError.get()).isNull();

                McpSyncClient client = connect(agent.token());
                client.initialize();
                CompletableFuture<McpSchema.CallToolResult> call = CompletableFuture.supplyAsync(() ->
                        client.callTool(new McpSchema.CallToolRequest("create_cards", Map.of(
                                "deckId", deck.getId(),
                                "cards", List.of(
                                        Map.of("front", "first valid card", "back", "b1"),
                                        Map.of("front", RACED_FRONT, "back", "b2"))))));

                // The bulk call is now blocked on the index entry held by the uncommitted INSERT.
                await("the raced insert to block on the unique index lock").atMost(Duration.ofSeconds(10))
                        .until(() -> jdbcTemplate.queryForObject(
                                "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND state = 'active'",
                                Integer.class) >= 1);

                releaseHolder.countDown();

                McpSchema.CallToolResult result = call.get(30, TimeUnit.SECONDS);
                assertThat(result.isError()).isTrue();
                assertThat(textContentOf(result)).contains("retry");

                assertThat(holder.get(5, TimeUnit.SECONDS)).isTrue();
                List<String> fronts = cardRepository.findAllByDeckId(deck.getId()).stream()
                        .map(Card::getFront)
                        .toList();
                // Atomic: only the holder's committed card persists; nothing from the batch does.
                assertThat(fronts).containsExactly(RACED_FRONT);
            } finally {
                releaseHolder.countDown();
                holderExecutor.shutdownNow();
            }
        }
    }

    // ======================== GET CARD ========================

    @Nested
    @DisplayName("get_card tool call")
    class GetCard {

        @Test
        @DisplayName("returns the token owner's card with its fields")
        void returnsOwnCard() throws Exception {
            Agent agent = newAgent("card-reader");
            Deck deck = newDeck(agent, "Readable");
            cardRepository.save(CardMother.createNew(deck, "¿Qué es un deck?", "Un grupo de tarjetas"));

            McpSyncClient client = connect(agent.token());
            client.initialize();
            long cardId = cardRepository.findAllByDeckId(deck.getId()).getFirst().getId();
            JsonNode payload = jsonOf(callToolJson(client, "get_card", Map.of("cardId", cardId)));

            assertThat(payload.get("id").asLong()).isEqualTo(cardId);
            assertThat(payload.get("front").asText()).isEqualTo("¿Qué es un deck?");
            assertThat(payload.get("back").asText()).isEqualTo("Un grupo de tarjetas");
            assertThat(payload.get("nextReviewDate").asText()).isNotBlank();
        }

        @Test
        @DisplayName("a foreign card and a missing card are indistinguishable (generic Card not found)")
        void foreignAndMissingCardsAreGenericNotFound() throws Exception {
            Agent alice = newAgent("card-reader-foreign");
            Agent mallory = newAgent("card-victim");
            Deck malloryDeck = newDeck(mallory, "Mallory Cards");
            Card malloryCard = cardRepository.save(CardMother.createNew(malloryDeck, "private front", "private back"));

            McpSyncClient client = connect(alice.token());
            client.initialize();

            McpSchema.CallToolResult foreign = client.callTool(
                    new McpSchema.CallToolRequest("get_card", Map.of("cardId", malloryCard.getId())));
            assertThat(foreign.isError()).isTrue();

            McpSchema.CallToolResult missing = client.callTool(
                    new McpSchema.CallToolRequest("get_card", Map.of("cardId", malloryCard.getId() + 99999)));
            assertThat(missing.isError()).isTrue();

            assertThat(textContentOf(foreign)).contains("Card not found");
            assertThat(textContentOf(missing)).isEqualTo(textContentOf(foreign));
        }
    }

    // ======================== LIST CARDS ========================

    @Nested
    @DisplayName("list_cards tool call")
    class ListCards {

        private Card newCardAt(Deck deck, String front, String back, Instant nextReviewDate) {
            Card card = CardMother.createNew(deck, front, back);
            card.setNextReviewDate(nextReviewDate);
            return cardRepository.save(card);
        }

        private static List<String> frontsOf(JsonNode payload) {
            List<String> fronts = new java.util.ArrayList<>();
            payload.get("cards").forEach(c -> fronts.add(c.get("front").asText()));
            return fronts;
        }

        @Test
        @DisplayName("returns only the cards of the connected user's deck")
        void returnsOnlyOwnersCards() throws Exception {
            Agent alice = newAgent("lister");
            Agent mallory = newAgent("lister-victim");
            Deck aliceDeck = newDeck(alice, "Alice Cards");
            newCardAt(aliceDeck, "A1", "back", Instant.now());
            newCardAt(aliceDeck, "A2", "back", Instant.now());
            Deck malloryDeck = newDeck(mallory, "Mallory Cards");
            newCardAt(malloryDeck, "M1", "back", Instant.now());

            McpSyncClient client = connect(alice.token());
            client.initialize();
            JsonNode payload = jsonOf(callToolJson(client, "list_cards", Map.of("deckId", aliceDeck.getId())));

            assertThat(frontsOf(payload)).containsExactly("A1", "A2");
        }

        @Test
        @DisplayName("a foreign deck and a missing deck are indistinguishable (generic Deck not found)")
        void foreignAndMissingDecksAreGenericNotFound() throws Exception {
            Agent alice = newAgent("lister-foreign");
            Agent mallory = newAgent("lister-victim-2");
            Deck malloryDeck = newDeck(mallory, "Mallory Hidden");

            McpSyncClient client = connect(alice.token());
            client.initialize();

            McpSchema.CallToolResult foreign = client.callTool(
                    new McpSchema.CallToolRequest("list_cards", Map.of("deckId", malloryDeck.getId())));
            assertThat(foreign.isError()).isTrue();

            McpSchema.CallToolResult missing = client.callTool(
                    new McpSchema.CallToolRequest("list_cards", Map.of("deckId", malloryDeck.getId() + 99999)));
            assertThat(missing.isError()).isTrue();

            assertThat(textContentOf(foreign)).contains("Deck not found");
            assertThat(textContentOf(missing)).isEqualTo(textContentOf(foreign));
        }

        @Test
        @DisplayName("paginates with the keyset scheme (pageSize, lastId, cursorValue)")
        void paginatesWithKeysetScheme() throws Exception {
            Agent agent = newAgent("card-paginator");
            Deck deck = newDeck(agent, "Paginated");
            Instant sharedDate = Instant.now().minusSeconds(60);
            newCardAt(deck, "Card 1", "back", sharedDate);
            newCardAt(deck, "Card 2", "back", sharedDate);
            newCardAt(deck, "Card 3", "back", sharedDate);

            McpSyncClient client = connect(agent.token());
            client.initialize();

            JsonNode page1 = jsonOf(callToolJson(client, "list_cards", Map.of("deckId", deck.getId(), "pageSize", 2)));
            assertThat(frontsOf(page1)).containsExactly("Card 1", "Card 2");
            JsonNode pagination = page1.get("pagination");
            assertThat(pagination.get("hasNext").asBoolean()).isTrue();
            long lastId = pagination.get("lastId").asLong();
            String cursorValue = pagination.get("cursorValue").asText();
            assertThat(lastId).isPositive();
            assertThat(cursorValue).isNotBlank();

            Map<String, Object> secondCall = new HashMap<>();
            secondCall.put("deckId", deck.getId());
            secondCall.put("pageSize", 2);
            secondCall.put("lastId", lastId);
            secondCall.put("cursorValue", cursorValue);
            JsonNode page2 = jsonOf(callToolJson(client, "list_cards", secondCall));

            assertThat(frontsOf(page2)).containsExactly("Card 3");
            assertThat(page2.get("pagination").get("hasNext").asBoolean()).isFalse();
        }

        @Test
        @DisplayName("a deck without cards returns an empty page, not an error")
        void emptyDeckReturnsEmptyPage() throws Exception {
            Agent agent = newAgent("empty-list");
            Deck deck = newDeck(agent, "Empty Deck");

            McpSyncClient client = connect(agent.token());
            client.initialize();
            JsonNode payload = jsonOf(callToolJson(client, "list_cards", Map.of("deckId", deck.getId())));

            assertThat(payload.get("cards").isArray()).isTrue();
            assertThat(payload.get("cards").size()).isZero();
            assertThat(payload.get("pagination").get("hasNext").asBoolean()).isFalse();
        }
    }

    // ======================== UPDATE CARD ========================

    @Nested
    @DisplayName("update_card tool call")
    class UpdateCard {

        private Card newCard(Deck deck, String front, String back) {
            return cardRepository.save(CardMother.createNew(deck, front, back));
        }

        @Test
        @DisplayName("updates front and back of the token owner's card")
        void updatesOwnCard() throws Exception {
            Agent agent = newAgent("updater");
            Deck deck = newDeck(agent, "Updatable");
            Card card = newCard(deck, "front v1", "back v1");

            McpSyncClient client = connect(agent.token());
            client.initialize();
            JsonNode payload = jsonOf(callToolJson(client, "update_card", Map.of(
                    "cardId", card.getId(), "front", "front v2", "back", "back v2")));

            assertThat(payload.get("id").asLong()).isEqualTo(card.getId());
            assertThat(payload.get("front").asText()).isEqualTo("front v2");
            assertThat(payload.get("back").asText()).isEqualTo("back v2");
        }

        @Test
        @DisplayName("partial update leaves the untouched field as is")
        void partialUpdateLeavesOtherField() throws Exception {
            Agent agent = newAgent("updater-partial");
            Deck deck = newDeck(agent, "Partially Updatable");
            Card card = newCard(deck, "front v1", "back v1");

            McpSyncClient client = connect(agent.token());
            client.initialize();
            JsonNode payload = jsonOf(callToolJson(client, "update_card", Map.of(
                    "cardId", card.getId(), "back", "back v2")));

            assertThat(payload.get("front").asText()).isEqualTo("front v1");
            assertThat(payload.get("back").asText()).isEqualTo("back v2");
        }

        @Test
        @DisplayName("front longer than 255 characters fails with the same validation as REST")
        void rejectsFrontLongerThan255() throws Exception {
            Agent agent = newAgent("updater-too-long");
            Deck deck = newDeck(agent, "Too Long");
            Card card = newCard(deck, "front v1", "back v1");

            McpSyncClient client = connect(agent.token());
            client.initialize();
            McpSchema.CallToolResult result = client.callTool(new McpSchema.CallToolRequest("update_card",
                    Map.of("cardId", card.getId(), "front", "x".repeat(256))));

            assertThat(result.isError()).isTrue();
            assertThat(textContentOf(result)).contains("255");
        }

        @Test
        @DisplayName("back longer than 5000 characters fails with the same validation as REST")
        void rejectsBackLongerThan5000() throws Exception {
            Agent agent = newAgent("updater-back-long");
            Deck deck = newDeck(agent, "Back Too Long");
            Card card = newCard(deck, "front v1", "back v1");

            McpSyncClient client = connect(agent.token());
            client.initialize();
            McpSchema.CallToolResult result = client.callTool(new McpSchema.CallToolRequest("update_card",
                    Map.of("cardId", card.getId(), "back", "x".repeat(5001))));

            assertThat(result.isError()).isTrue();
            assertThat(textContentOf(result)).contains("5000");
        }

        @Test
        @DisplayName("a foreign card and a missing card are indistinguishable (generic Card not found)")
        void foreignAndMissingCardsAreGenericNotFound() throws Exception {
            Agent alice = newAgent("updater-foreign");
            Agent mallory = newAgent("updater-card-victim");
            Deck malloryDeck = newDeck(mallory, "Mallory Untouchable");
            Card malloryCard = newCard(malloryDeck, "private", "back");

            McpSyncClient client = connect(alice.token());
            client.initialize();

            McpSchema.CallToolResult foreign = client.callTool(new McpSchema.CallToolRequest("update_card",
                    Map.of("cardId", malloryCard.getId(), "front", "Hijacked")));
            assertThat(foreign.isError()).isTrue();

            McpSchema.CallToolResult missing = client.callTool(new McpSchema.CallToolRequest("update_card",
                    Map.of("cardId", malloryCard.getId() + 99999, "front", "Hijacked")));
            assertThat(missing.isError()).isTrue();

            assertThat(textContentOf(foreign)).contains("Card not found");
            assertThat(textContentOf(missing)).isEqualTo(textContentOf(foreign));
            assertThat(cardRepository.findById(malloryCard.getId()).orElseThrow().getFront())
                    .isEqualTo("private");
        }
    }

    // ======================== DELETE CARD ========================

    @Nested
    @DisplayName("delete_card tool call")
    class DeleteCard {

        @Test
        @DisplayName("deletes the token owner's card and recomputes the deck's pending flag")
        void deletesOwnCardAndRecomputesPendingFlag() throws Exception {
            Agent agent = newAgent("card-deleter");
            Deck deck = newDeck(agent, "Doomed Cards");
            Card card = cardRepository.save(CardMother.createNew(deck, "front", "back"));
            deck.setHasPendingCards(true);
            deckRepository.save(deck);

            McpSyncClient client = connect(agent.token());
            client.initialize();
            JsonNode payload = jsonOf(callToolJson(client, "delete_card", Map.of("cardId", card.getId())));

            assertThat(payload.get("deleted").asBoolean()).isTrue();
            assertThat(payload.get("id").asLong()).isEqualTo(card.getId());
            assertThat(cardRepository.findAllByDeckId(deck.getId())).isEmpty();
            assertThat(deckRepository.findById(deck.getId()).orElseThrow().getHasPendingCards()).isFalse();
        }

        @Test
        @DisplayName("a foreign card and a missing card are indistinguishable (generic Card not found)")
        void foreignAndMissingCardsAreGenericNotFound() throws Exception {
            Agent alice = newAgent("card-eraser");
            Agent mallory = newAgent("card-eraser-victim");
            Deck malloryDeck = newDeck(mallory, "Mallory Precious Cards");
            Card malloryCard = cardRepository.save(CardMother.createNew(malloryDeck, "private", "back"));

            McpSyncClient client = connect(alice.token());
            client.initialize();

            McpSchema.CallToolResult foreign = client.callTool(
                    new McpSchema.CallToolRequest("delete_card", Map.of("cardId", malloryCard.getId())));
            assertThat(foreign.isError()).isTrue();

            McpSchema.CallToolResult missing = client.callTool(
                    new McpSchema.CallToolRequest("delete_card", Map.of("cardId", malloryCard.getId() + 99999)));
            assertThat(missing.isError()).isTrue();

            assertThat(textContentOf(foreign)).contains("Card not found");
            assertThat(textContentOf(missing)).isEqualTo(textContentOf(foreign));
            assertThat(cardRepository.findById(malloryCard.getId())).isPresent();
        }
    }

    // ======================== LIST DECKS KEYSET (large sets) ========================

    @Nested
    @DisplayName("list_decks keyset pagination over large sets")
    class ListDecksKeyset {

        @Test
        @DisplayName("walks a large deck set deterministically with the id tiebreaker on equal createdAt")
        void walksLargeDeckSetWithKeysetPagination() throws Exception {
            Agent agent = newAgent("walker");
            Instant sharedCreatedAt = Instant.now().minusSeconds(60);
            for (int i = 1; i <= 60; i++) {
                newDeckAt(agent, String.format("Deck %03d", i), sharedCreatedAt);
            }

            McpSyncClient client = connect(agent.token());
            client.initialize();

            List<String> seen = new java.util.ArrayList<>();
            JsonNode page = jsonOf(callToolJson(client, "list_decks", Map.of("pageSize", 25)));
            while (true) {
                seen.addAll(deckNamesOf(page));
                JsonNode pagination = page.get("pagination");
                if (!pagination.get("hasNext").asBoolean()) {
                    break;
                }
                Map<String, Object> next = new HashMap<>();
                next.put("pageSize", 25);
                next.put("lastId", pagination.get("lastId").asLong());
                next.put("cursorValue", pagination.get("cursorValue").asText());
                page = jsonOf(callToolJson(client, "list_decks", next));
            }

            assertThat(seen).hasSize(60);
            assertThat(seen).doesNotHaveDuplicates();
            List<String> expected = new java.util.ArrayList<>();
            for (int i = 1; i <= 60; i++) {
                expected.add(String.format("Deck %03d", i));
            }
            assertThat(seen).containsExactlyElementsOf(expected);
        }

        @Test
        @DisplayName("pageSize above 100 falls back to the REST default of 15")
        void pageSizeAbove100FallsBackToRestDefault() throws Exception {
            Agent agent = newAgent("clamp");
            for (int i = 1; i <= 20; i++) {
                newDeck(agent, "Deck " + i);
            }

            McpSyncClient client = connect(agent.token());
            client.initialize();
            JsonNode page = jsonOf(callToolJson(client, "list_decks", Map.of("pageSize", 250)));

            assertThat(page.get("decks").size()).isEqualTo(15);
        }
    }

    // ======================== RATE LIMITING ========================

    @Nested
    @DisplayName("Per-user rate limiting of tool calls")
    class RateLimiting {

        // Mirrors MCP_RATE_LIMIT_PER_MINUTE=5 set on this test context.
        private static final int LIMIT = 5;

        @Test
        @DisplayName("a burst of N+1 tool calls succeeds N times and rejects the excess with a clear rate limit error")
        void burstRejectsExcessWithClearError() {
            Agent agent = newAgent("burst");
            McpSyncClient client = connect(agent.token());
            client.initialize();

            for (int i = 0; i < LIMIT; i++) {
                callToolJson(client, "list_decks", Map.of());
            }

            McpSchema.CallToolResult limited = client.callTool(
                    new McpSchema.CallToolRequest("list_decks", Map.of()));

            assertThat(limited.isError()).isTrue();
            assertThat(textContentOf(limited))
                    .containsIgnoringCase("rate limit")
                    .contains("5");
        }

        @Test
        @DisplayName("the bucket is per user: one user's exhausted bucket does not block another")
        void bucketIsPerUser() throws Exception {
            Agent exhausted = newAgent("exhausted");
            Agent other = newAgent("other");
            McpSyncClient exhaustedClient = connect(exhausted.token());
            McpSyncClient otherClient = connect(other.token());
            exhaustedClient.initialize();
            otherClient.initialize();

            for (int i = 0; i < LIMIT; i++) {
                callToolJson(exhaustedClient, "list_decks", Map.of());
            }
            McpSchema.CallToolResult limited = exhaustedClient.callTool(
                    new McpSchema.CallToolRequest("list_decks", Map.of()));
            assertThat(limited.isError()).isTrue();

            JsonNode payload = jsonOf(callToolJson(otherClient, "list_decks", Map.of()));
            assertThat(payload.get("decks").isArray()).isTrue();
        }
    }

    // ======================== LAST USED AT ========================

    @Nested
    @DisplayName("Agent token lastUsedAt")
    class LastUsedAt {

        @Test
        @DisplayName("a successful tool call updates lastUsedAt, visible via GET /users/me/agent-tokens, throttled to 1/min")
        void successfulToolCallUpdatesLastUsedAtThrottled() throws Exception {
            Agent agent = newAgent("last-used");
            McpSyncClient client = connect(agent.token());
            client.initialize();
            callToolJson(client, "list_decks", Map.of());

            String jwt = jwtService.generateToken(securityUserOf(agent.user()));
            HttpResponse<String> firstResponse = rawGet("/users/me/agent-tokens", "Bearer " + jwt);
            assertThat(firstResponse.statusCode()).isEqualTo(200);
            JsonNode firstLastUsedAt = jsonOf(firstResponse.body()).get(0).get("lastUsedAt");
            assertThat(firstLastUsedAt.isNull()).isFalse();
            assertThat(firstLastUsedAt.asText()).isNotBlank();

            callToolJson(client, "list_decks", Map.of());
            HttpResponse<String> secondResponse = rawGet("/users/me/agent-tokens", "Bearer " + jwt);
            assertThat(secondResponse.statusCode()).isEqualTo(200);
            assertThat(jsonOf(secondResponse.body()).get(0).get("lastUsedAt").asText())
                    .isEqualTo(firstLastUsedAt.asText());
        }

        @Test
        @DisplayName("a failed tool call does not update lastUsedAt")
        void failedToolCallDoesNotUpdateLastUsedAt() throws Exception {
            Agent agent = newAgent("failed-tool");
            McpSyncClient client = connect(agent.token());
            client.initialize();
            McpSchema.CallToolResult failed = client.callTool(new McpSchema.CallToolRequest("list_decks",
                    Map.of("cursorValue", "not-an-instant")));
            assertThat(failed.isError()).isTrue();

            String jwt = jwtService.generateToken(securityUserOf(agent.user()));
            HttpResponse<String> response = rawGet("/users/me/agent-tokens", "Bearer " + jwt);
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(jsonOf(response.body()).get(0).get("lastUsedAt").isNull()).isTrue();
        }
    }

    // ======================== AUTH KO ========================

    @Nested
    @DisplayName("Agent Token rejections before any tool runs")
    class AuthRejections {

        @Test
        @DisplayName("missing Authorization header → 401 Agent Token Required")
        void missingHeader() throws Exception {
            HttpResponse<String> response = rawGet("/mcp", null);
            assertThat(response.statusCode()).isEqualTo(401);
            assertThat(response.headers().firstValue("Content-Type").orElse(""))
                    .contains("application/problem+json");
            assertThat(response.body()).contains("Agent Token Required");
        }

        @Test
        @DisplayName("malformed token (no fat_ prefix) → 401 Invalid Agent Token")
        void malformedToken() throws Exception {
            HttpResponse<String> response = rawGet("/mcp", "Bearer eyJhbGciOiJIUzI1NiJ9.invalid");
            assertThat(response.statusCode()).isEqualTo(401);
            assertThat(response.body()).contains("Invalid Agent Token");
        }

        @Test
        @DisplayName("unknown well-formed token → 401 Invalid Agent Token")
        void unknownToken() throws Exception {
            HttpResponse<String> response = rawGet("/mcp",
                    "Bearer fat_knownFormatButNeverIssuedValue1234567890");
            assertThat(response.statusCode()).isEqualTo(401);
            assertThat(response.body()).contains("Invalid Agent Token");
        }

        @Test
        @DisplayName("revoked token → 401 Invalid Agent Token")
        void revokedToken() throws Exception {
            Agent agent = newAgent("revoked");
            agentTokenService.revoke(agent.user().getId(),
                    agentTokenService.list(agent.user().getId()).get(0).id());

            HttpResponse<String> response = rawGet("/mcp", "Bearer " + agent.token());
            assertThat(response.statusCode()).isEqualTo(401);
            assertThat(response.body()).contains("Invalid Agent Token");
        }

        @Test
        @DisplayName("a valid JWT must NOT grant MCP access (JWT filter skips /mcp)")
        void jwtDoesNotGrantMcpAccess() throws Exception {
            Agent agent = newAgent("jwtuser");
            String jwt = jwtService.generateToken(securityUserOf(agent.user()));

            HttpResponse<String> response = rawGet("/mcp", "Bearer " + jwt);
            assertThat(response.statusCode()).isEqualTo(401);
            assertThat(response.body()).contains("Invalid Agent Token");
        }

        @Test
        @DisplayName("a real MCP client with a revoked token cannot even complete the handshake")
        void realClientFailsHandshakeWithRevokedToken() {
            Agent agent = newAgent("revokedclient");
            agentTokenService.revoke(agent.user().getId(),
                    agentTokenService.list(agent.user().getId()).get(0).id());

            McpSyncClient client = connect(agent.token());
            assertThatThrownBy(client::initialize).isInstanceOf(RuntimeException.class);
        }
    }
}
