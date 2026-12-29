package com.cards.api.controller;

import com.cards.api.config.ApplicationConfig;
import com.cards.api.controller.user.AgentTokenController;
import com.cards.api.dto.SecurityUser;
import com.cards.api.dto.response.AgentTokenCreatedResponse;
import com.cards.api.dto.response.AgentTokenResponse;
import com.cards.api.exception.ResourceNotFoundException;
import com.cards.api.exception.domain.AgentTokenLimitExceededException;
import com.cards.api.infraestructure.config.Config;
import com.cards.api.repo.AgentTokenRepository;
import com.cards.api.repo.UserRepository;
import com.cards.api.security.SecurityConfig;
import com.cards.api.service.AgentTokenService;import com.cards.api.service.CustomUserDetailService;
import com.cards.api.service.JwtService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

@WebMvcTest(AgentTokenController.class)
@Import({SecurityConfig.class, ApplicationConfig.class, Config.class})
@DisplayName("AgentTokenController")
class AgentTokenControllerTest {

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private AgentTokenService agentTokenService;
    @MockitoBean
    private JwtService jwtService;
    @MockitoBean
    private AgentTokenRepository agentTokenRepository;
    @MockitoBean
    private CustomUserDetailService customUserDetailService;
    @MockitoBean
    private UserRepository userRepository;

    private static final Long USER_ID = 1L;
    private static final Instant CREATED_AT = Instant.parse("2026-01-01T00:00:00Z");
    private static final Instant LAST_USED_AT = Instant.parse("2026-01-02T10:00:00Z");

    private static SecurityUser securityUser() {
        return new SecurityUser(USER_ID, "testuser", "test@email.com", "hash", "America/Buenos_Aires",
            List.of(new SimpleGrantedAuthority("ROLE_USER")));
    }

    // ======================== POST /users/me/agent-tokens ========================

    @Nested
    @DisplayName("POST /users/me/agent-tokens")
    class Create {

        @Test
        @DisplayName("should return 201 with the raw token shown once plus metadata")
        void shouldReturn201WithTokenShownOnce() {
            when(agentTokenService.create(USER_ID, "Claude Code"))
                .thenReturn(new AgentTokenCreatedResponse("fat_5Yw2r3Jp9xQz1vLmKd8sTnB4hG6cE0aU7iO5tR2sXwY",
                    3L, "Claude Code", CREATED_AT));

            var result = assertThat(mvc.post().uri("/users/me/agent-tokens")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                        "name": "Claude Code"
                    }
                    """)
                .with(user(securityUser())));
            result.hasStatus(HttpStatus.CREATED);
            result.bodyJson().extractingPath("$.token").asString()
                .isEqualTo("fat_5Yw2r3Jp9xQz1vLmKd8sTnB4hG6cE0aU7iO5tR2sXwY");
            result.bodyJson().extractingPath("$.id").asNumber().isEqualTo(3);
            result.bodyJson().extractingPath("$.name").asString().isEqualTo("Claude Code");
            result.bodyJson().extractingPath("$.createdAt").asString().isEqualTo("2026-01-01T00:00:00Z");
        }

        @Test
        @DisplayName("should return 400 when the name is blank")
        void shouldReturn400ForBlankName() {
            assertThat(mvc.post().uri("/users/me/agent-tokens")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                        "name": " "
                    }
                    """)
                .with(user(securityUser())))
                .hasStatus(HttpStatus.BAD_REQUEST);
        }

        @Test
        @DisplayName("should return 409 when the active token cap is exceeded")
        void shouldReturn409WhenCapExceeded() {
            when(agentTokenService.create(anyLong(), any(String.class)))
                .thenThrow(new AgentTokenLimitExceededException(AgentTokenService.MAX_ACTIVE_TOKENS_PER_USER));

            assertThat(mvc.post().uri("/users/me/agent-tokens")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                        "name": "sixth"
                    }
                    """)
                .with(user(securityUser())))
                .hasStatus(HttpStatus.CONFLICT);
        }

        @Test
        @DisplayName("should return 401 without authentication")
        void shouldReturn401WithoutAuthentication() {
            assertThat(mvc.post().uri("/users/me/agent-tokens")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                        "name": "Claude Code"
                    }
                    """))
                .hasStatus(HttpStatus.UNAUTHORIZED);
        }
    }

    // ======================== GET /users/me/agent-tokens ========================

    @Nested
    @DisplayName("GET /users/me/agent-tokens")
    class ListActive {

        @Test
        @DisplayName("should return 200 with metadata only, never the token value")
        void shouldReturn200WithMetadataOnly() {
            when(agentTokenService.list(USER_ID)).thenReturn(List.of(
                new AgentTokenResponse(3L, "Claude Code", CREATED_AT, LAST_USED_AT),
                new AgentTokenResponse(4L, "Codex", CREATED_AT, null)
            ));

            var result = assertThat(mvc.get().uri("/users/me/agent-tokens")
                .with(user(securityUser())));
            result.hasStatusOk();
            result.bodyJson().extractingPath("$[0].id").asNumber().isEqualTo(3);
            result.bodyJson().extractingPath("$[0].name").asString().isEqualTo("Claude Code");
            result.bodyJson().extractingPath("$[0].createdAt").asString().isEqualTo("2026-01-01T00:00:00Z");
            result.bodyJson().extractingPath("$[0].lastUsedAt").asString().isEqualTo("2026-01-02T10:00:00Z");
            result.bodyJson().extractingPath("$[1].lastUsedAt").isNull();
        }

        @Test
        @DisplayName("should not include a token or tokenHash field in the list")
        void shouldNeverIncludeTokenValues() {
            when(agentTokenService.list(USER_ID)).thenReturn(List.of(
                new AgentTokenResponse(3L, "Claude Code", CREATED_AT, null)
            ));

            assertThat(mvc.get().uri("/users/me/agent-tokens")
                .with(user(securityUser())))
                .hasStatusOk()
                .bodyText()
                .doesNotContain("\"token\"", "\"tokenHash\"");
        }

        @Test
        @DisplayName("should return 401 without authentication")
        void shouldReturn401WithoutAuthentication() {
            assertThat(mvc.get().uri("/users/me/agent-tokens"))
                .hasStatus(HttpStatus.UNAUTHORIZED);
        }
    }

    // ======================== DELETE /users/me/agent-tokens/{tokenId} ========================

    @Nested
    @DisplayName("DELETE /users/me/agent-tokens/{tokenId}")
    class Revoke {

        @Test
        @DisplayName("should return 204 on successful revocation")
        void shouldReturn204OnRevocation() {
            assertThat(mvc.delete().uri("/users/me/agent-tokens/3")
                .with(user(securityUser())))
                .hasStatus(HttpStatus.NO_CONTENT);

            verify(agentTokenService).revoke(USER_ID, 3L);
        }

        @Test
        @DisplayName("should return 404 when the token does not exist or belongs to another user")
        void shouldReturn404ForUnknownOrForeignToken() {
            doThrow(new ResourceNotFoundException("Agent token not found"))
                .when(agentTokenService).revoke(anyLong(), anyLong());

            assertThat(mvc.delete().uri("/users/me/agent-tokens/999")
                .with(user(securityUser())))
                .hasStatus(HttpStatus.NOT_FOUND);
        }

        @Test
        @DisplayName("should return 401 without authentication")
        void shouldReturn401WithoutAuthentication() {
            assertThat(mvc.delete().uri("/users/me/agent-tokens/3"))
                .hasStatus(HttpStatus.UNAUTHORIZED);

            verify(agentTokenService, never()).revoke(any(), any());
        }
    }
}
