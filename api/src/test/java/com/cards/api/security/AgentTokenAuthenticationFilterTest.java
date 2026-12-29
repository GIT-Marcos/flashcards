package com.cards.api.security;

import com.cards.api.dto.SecurityUser;
import com.cards.api.entity.AgentToken;
import com.cards.api.repo.AgentTokenRepository;
import com.cards.api.service.CustomUserDetailService;
import com.cards.api.util.Sha256Utils;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("AgentTokenAuthenticationFilter")
class AgentTokenAuthenticationFilterTest {

    private static final String RAW_TOKEN =
        "fat_5Yw2r3Jp9xQz1vLmKd8sTnB4hG6cE0aU7iO5tR2sXwY";
    // Canonical SHA-256 of the raw token (same contract the filter uses to look it up).
    private static final String TOKEN_HASH = Sha256Utils.sha256Hex(RAW_TOKEN);
    private static final Long USER_ID = 1L;

    @Mock
    private AgentTokenRepository agentTokenRepository;
    @Mock
    private CustomUserDetailService customUserDetailService;
    @Mock
    private MockFilterChain filterChain;

    private AgentTokenAuthenticationFilter filter;

    @BeforeEach
    void setUp() {
        filter = new AgentTokenAuthenticationFilter(
            agentTokenRepository, customUserDetailService, new ObjectMapper());
        SecurityContextHolder.clearContext();
    }

    private SecurityUser createSecurityUser() {
        Collection<GrantedAuthority> authorities = List.of(new SimpleGrantedAuthority("ROLE_USER"));
        return new SecurityUser(USER_ID, "agentuser", "agent@test.com", "hashed", "UTC", authorities);
    }

    private MockHttpServletRequest requestAt(String path, String authorizationHeader) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        if (authorizationHeader != null) {
            request.addHeader("Authorization", authorizationHeader);
        }
        return request;
    }

    private MockHttpServletResponse runFilter(MockHttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilterInternal(request, response, filterChain);
        return response;
    }

    private void givenActiveToken() {
        givenToken(null);
    }

    private void givenToken(Instant revokedAt) {
        AgentToken token = new AgentToken(USER_ID, "Claude Code", TOKEN_HASH);
        token.setRevokedAt(revokedAt);
        when(agentTokenRepository.findByTokenHash(TOKEN_HASH)).thenReturn(Optional.of(token));
    }

    // ======================== MISSING HEADER ========================

    @Nested
    @DisplayName("Missing Authorization header")
    class MissingHeader {

        @Test
        @DisplayName("should reject /mcp without Authorization header with clear 401")
        void shouldRejectWithoutHeader() throws Exception {
            MockHttpServletResponse response = runFilter(requestAt("/mcp", null));

            assertThat(response.getStatus()).isEqualTo(401);
            assertThat(response.getContentAsString())
                .contains("Agent Token Required")
                .contains("Bearer");
            verify(filterChain, never()).doFilter(any(), any());
            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        }
    }

    // ======================== MALFORMED TOKEN ========================

    @Nested
    @DisplayName("Malformed agent token")
    class MalformedToken {

        @Test
        @DisplayName("should reject a non-Bearer Authorization header")
        void shouldRejectNonBearerHeader() throws Exception {
            MockHttpServletResponse response = runFilter(requestAt("/mcp", "Basic dXNlcjpwYXNz"));

            assertThat(response.getStatus()).isEqualTo(401);
            assertThat(response.getContentAsString()).contains("Invalid Agent Token");
            verify(filterChain, never()).doFilter(any(), any());
        }

        @Test
        @DisplayName("should reject a Bearer token without the agent token prefix")
        void shouldRejectTokenWithoutPrefix() throws Exception {
            MockHttpServletResponse response = runFilter(requestAt("/mcp", "Bearer eyJhbGciOiJIUzI1NiJ9"));

            assertThat(response.getStatus()).isEqualTo(401);
            assertThat(response.getContentAsString()).contains("Invalid Agent Token");
            verify(filterChain, never()).doFilter(any(), any());
            verifyNoInteractions(agentTokenRepository);
        }

        @Test
        @DisplayName("should reject a blank Bearer token")
        void shouldRejectBlankToken() throws Exception {
            MockHttpServletResponse response = runFilter(requestAt("/mcp", "Bearer "));

            assertThat(response.getStatus()).isEqualTo(401);
            assertThat(response.getContentAsString()).contains("Invalid Agent Token");
            verify(filterChain, never()).doFilter(any(), any());
        }
    }

    // ======================== UNKNOWN TOKEN ========================

    @Nested
    @DisplayName("Unknown agent token")
    class UnknownToken {

        @Test
        @DisplayName("should reject a well-formed token that has no row (unknown)")
        void shouldRejectUnknownToken() throws Exception {
            when(agentTokenRepository.findByTokenHash(TOKEN_HASH)).thenReturn(Optional.empty());

            MockHttpServletResponse response =
                runFilter(requestAt("/mcp", "Bearer " + RAW_TOKEN));

            assertThat(response.getStatus()).isEqualTo(401);
            assertThat(response.getContentAsString())
                .contains("Invalid Agent Token")
                .contains("unknown or has been revoked");
            verify(filterChain, never()).doFilter(any(), any());
            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        }
    }

    // ======================== REVOKED TOKEN ========================

    @Nested
    @DisplayName("Revoked agent token")
    class RevokedToken {

        @Test
        @DisplayName("should reject a revoked token with clear 401")
        void shouldRejectRevokedToken() throws Exception {
            givenToken(Instant.parse("2026-01-01T00:00:00Z"));

            MockHttpServletResponse response =
                runFilter(requestAt("/mcp", "Bearer " + RAW_TOKEN));

            assertThat(response.getStatus()).isEqualTo(401);
            assertThat(response.getContentAsString())
                .contains("Invalid Agent Token")
                .contains("unknown or has been revoked");
            verify(filterChain, never()).doFilter(any(), any());
            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        }
    }

    // ======================== USER GONE ========================

    @Nested
    @DisplayName("Token owner no longer exists")
    class UserGone {

        @Test
        @DisplayName("should reject when the token's user cannot be loaded")
        void shouldRejectWhenUserMissing() throws Exception {
            givenActiveToken();
            when(customUserDetailService.loadByUserId(USER_ID))
                .thenThrow(new com.cards.api.exception.ResourceNotFoundException("User not found"));

            MockHttpServletResponse response =
                runFilter(requestAt("/mcp", "Bearer " + RAW_TOKEN));

            assertThat(response.getStatus()).isEqualTo(401);
            assertThat(response.getContentAsString()).contains("Invalid Agent Token");
            verify(filterChain, never()).doFilter(any(), any());
        }
    }

    // ======================== VALID TOKEN ========================

    @Nested
    @DisplayName("Valid agent token")
    class ValidToken {

        @Test
        @DisplayName("should set the token owner's identity in the SecurityContext and continue")
        void shouldSetAuthenticationAndContinue() throws Exception {
            givenActiveToken();
            SecurityUser securityUser = createSecurityUser();
            when(customUserDetailService.loadByUserId(USER_ID)).thenReturn(securityUser);

            MockHttpServletRequest request = requestAt("/mcp", "Bearer " + RAW_TOKEN);
            MockHttpServletResponse response = runFilter(request);

            assertThat(response.getStatus()).isEqualTo(200);
            verify(filterChain).doFilter(request, response);
            var authentication = SecurityContextHolder.getContext().getAuthentication();
            assertThat(authentication).isNotNull();
            assertThat(authentication.getPrincipal()).isEqualTo(securityUser);
            assertThat(authentication.getAuthorities())
                .extracting(GrantedAuthority::getAuthority)
                .containsExactly("ROLE_USER");
        }

        @Test
        @DisplayName("should expose the agent token id in the authentication details")
        void shouldExposeTokenIdInDetails() throws Exception {
            AgentToken token = new AgentToken(USER_ID, "Claude Code", TOKEN_HASH);
            org.springframework.test.util.ReflectionTestUtils.setField(token, "id", 42L);
            when(agentTokenRepository.findByTokenHash(TOKEN_HASH)).thenReturn(Optional.of(token));
            SecurityUser securityUser = createSecurityUser();
            when(customUserDetailService.loadByUserId(USER_ID)).thenReturn(securityUser);

            runFilter(requestAt("/mcp", "Bearer " + RAW_TOKEN));

            assertThat(SecurityContextHolder.getContext().getAuthentication().getDetails())
                .isEqualTo(new AgentTokenAuthenticationDetails(42L));
        }

        @Test
        @DisplayName("should not override an existing authentication")
        void shouldNotOverrideExistingAuthentication() throws Exception {
            SecurityUser existing = createSecurityUser();
            SecurityContextHolder.getContext()
                .setAuthentication(new org.springframework.security.authentication
                    .UsernamePasswordAuthenticationToken(existing, null, existing.getAuthorities()));

            MockHttpServletResponse response =
                runFilter(requestAt("/mcp", "Bearer " + RAW_TOKEN));

            assertThat(SecurityContextHolder.getContext().getAuthentication().getPrincipal())
                .isSameAs(existing);
            verifyNoInteractions(agentTokenRepository);
            verify(filterChain).doFilter(any(), any());
        }
    }

    // ======================== PATH MATCHING ========================

    @Nested
    @DisplayName("Path matching")
    class PathMatching {

        @Test
        @DisplayName("should process /mcp and /mcp/** requests")
        void shouldProcessMcpPaths() {
            assertThat(filter.shouldNotFilter(requestAt("/mcp", null))).isFalse();
            assertThat(filter.shouldNotFilter(requestAt("/mcp/", null))).isFalse();
        }

        @Test
        @DisplayName("should skip non-MCP requests, including paths that merely start with /mcp")
        void shouldSkipNonMcpPaths() {
            assertThat(filter.shouldNotFilter(requestAt("/decks", null))).isTrue();
            assertThat(filter.shouldNotFilter(requestAt("/mcp-evil", null))).isTrue();
            assertThat(filter.shouldNotFilter(requestAt("/users/me", null))).isTrue();
        }
    }
}
