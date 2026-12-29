package com.cards.api.integration.mcp;

import com.cards.api.dto.response.AgentTokenCreatedResponse;
import com.cards.api.dto.SecurityUser;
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
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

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
