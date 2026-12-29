package com.cards.api.integration.mcp;

import com.cards.api.dto.response.AgentTokenCreatedResponse;
import com.cards.api.dto.SecurityUser;
import com.cards.api.entity.Deck;
import com.cards.api.entity.User;
import com.cards.api.infraestructure.mother.DeckMother;
import com.cards.api.infraestructure.mother.UserMother;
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
            List<String> deckNames = new java.util.ArrayList<>();
            payload.get("decks").forEach(d -> deckNames.add(d.get("name").asText()));
            assertThat(deckNames).containsExactly("Alice Biology", "Alice Spanish");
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

            List<String> remaining = new java.util.ArrayList<>();
            page2.get("decks").forEach(d -> remaining.add(d.get("name").asText()));
            assertThat(remaining).containsExactly("Deck 3");
            assertThat(page2.get("pagination").get("hasNext").asBoolean()).isFalse();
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
