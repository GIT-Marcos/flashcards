package com.cards.api.security;

import com.cards.api.dto.SecurityUser;
import com.cards.api.exception.ResourceNotFoundException;
import com.cards.api.service.CustomUserDetailService;
import com.cards.api.service.JwtService;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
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

import java.util.Collection;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("JwtAuthenticationFilter")
class JwtAuthenticationFilterTest {

    @Mock
    private JwtService jwtService;
    @Mock
    private CustomUserDetailService customUserDetailService;
    @Mock
    private MockFilterChain filterChain;

    private JwtAuthenticationFilter filter;

    private static final String VALID_TOKEN = "valid.jwt.token";
    private static final Long USER_ID = 1L;

    @BeforeEach
    void setUp() {
        filter = new JwtAuthenticationFilter(jwtService, customUserDetailService);
        SecurityContextHolder.clearContext();
    }

    private SecurityUser createSecurityUser() {
        Collection<GrantedAuthority> authorities = List.of(new SimpleGrantedAuthority("ROLE_USER"));
        return new SecurityUser(USER_ID, "testuser", "test@email.com", "hashed", "UTC", authorities);
    }

    private MockHttpServletRequest requestWithBearer(String token) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer " + token);
        return request;
    }

    // ======================== VALID TOKEN ========================

    @Nested
    @DisplayName("Valid ACCESS JWT")
    class ValidJwt {

        @Test
        @DisplayName("should set authentication in SecurityContext when token is valid")
        void shouldSetAuthentication() throws Exception {
            SecurityUser securityUser = createSecurityUser();
            MockHttpServletRequest request = requestWithBearer(VALID_TOKEN);
            MockHttpServletResponse response = new MockHttpServletResponse();

            when(jwtService.extractAccessTokenUserId(VALID_TOKEN)).thenReturn(USER_ID);
            when(customUserDetailService.loadByUserId(USER_ID)).thenReturn(securityUser);

            filter.doFilterInternal(request, response, filterChain);

            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNotNull();
            assertThat(SecurityContextHolder.getContext().getAuthentication().getName()).isEqualTo("testuser");
            verify(filterChain).doFilter(request, response);
        }

        @Test
        @DisplayName("should NOT override existing authentication when already set")
        void shouldNotOverrideExistingAuth() throws Exception {
            MockHttpServletRequest request = requestWithBearer(VALID_TOKEN);
            MockHttpServletResponse response = new MockHttpServletResponse();

            SecurityUser securityUser = createSecurityUser();
            var existingAuth = new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                securityUser, null, securityUser.getAuthorities());
            SecurityContextHolder.getContext().setAuthentication(existingAuth);

            filter.doFilterInternal(request, response, filterChain);

            verify(jwtService, never()).extractAccessTokenUserId(anyString());
            assertThat(SecurityContextHolder.getContext().getAuthentication()).isEqualTo(existingAuth);
            verify(filterChain).doFilter(request, response);
        }
    }

    // ======================== NO AUTH HEADER ========================

    @Nested
    @DisplayName("No Authorization header")
    class NoAuthHeader {

        @Test
        @DisplayName("should pass through filter chain when no Authorization header")
        void shouldPassThroughWhenNoHeader() throws Exception {
            MockHttpServletRequest request = new MockHttpServletRequest();
            MockHttpServletResponse response = new MockHttpServletResponse();

            filter.doFilterInternal(request, response, filterChain);

            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
            verify(filterChain).doFilter(request, response);
            verifyNoInteractions(jwtService);
        }

        @Test
        @DisplayName("should pass through when Authorization header does not start with Bearer")
        void shouldPassThroughWhenNotBearer() throws Exception {
            MockHttpServletRequest request = new MockHttpServletRequest();
            request.addHeader("Authorization", "Basic dXNlcjpwYXNz");
            MockHttpServletResponse response = new MockHttpServletResponse();

            filter.doFilterInternal(request, response, filterChain);

            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
            verify(filterChain).doFilter(request, response);
            verifyNoInteractions(jwtService);
        }

        @Test
        @DisplayName("should pass through when Authorization header has only 'Bearer ' without token")
        void shouldPassThroughWhenBearerOnly() throws Exception {
            MockHttpServletRequest request = new MockHttpServletRequest();
            request.addHeader("Authorization", "Bearer ");
            MockHttpServletResponse response = new MockHttpServletResponse();

            filter.doFilterInternal(request, response, filterChain);

            verify(filterChain).doFilter(request, response);
            verifyNoInteractions(jwtService);
        }
    }

    // ======================== INVALID / NON-ACCESS TOKENS ========================

    @Nested
    @DisplayName("Ignored tokens")
    class IgnoredTokens {

        @Test
        @DisplayName("should continue anonymously when token is malformed or invalid")
        void shouldContinueWhenInvalidToken() throws Exception {
            MockHttpServletRequest request = requestWithBearer("invalid.token");
            MockHttpServletResponse response = new MockHttpServletResponse();

            when(jwtService.extractAccessTokenUserId("invalid.token"))
                .thenThrow(new JwtException("Invalid token"));

            filter.doFilterInternal(request, response, filterChain);

            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
            verify(filterChain).doFilter(request, response);
        }

        @Test
        @DisplayName("should continue anonymously when token is expired")
        void shouldContinueWhenExpiredToken() throws Exception {
            MockHttpServletRequest request = requestWithBearer("expired.token");
            MockHttpServletResponse response = new MockHttpServletResponse();

            when(jwtService.extractAccessTokenUserId("expired.token"))
                .thenThrow(new ExpiredJwtException(null, null, "Token expired"));

            filter.doFilterInternal(request, response, filterChain);

            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
            verify(filterChain).doFilter(request, response);
        }

        @Test
        @DisplayName("should continue anonymously when token is not an ACCESS token")
        void shouldContinueWhenTokenTypeIsNotAccess() throws Exception {
            MockHttpServletRequest request = requestWithBearer("unsubscribe.token");
            MockHttpServletResponse response = new MockHttpServletResponse();

            when(jwtService.extractAccessTokenUserId("unsubscribe.token")).thenReturn(null);

            filter.doFilterInternal(request, response, filterChain);

            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
            verify(customUserDetailService, never()).loadByUserId(anyLong());
            verify(filterChain).doFilter(request, response);
        }

        @Test
        @DisplayName("should continue anonymously when user no longer exists")
        void shouldContinueWhenUserNotFound() throws Exception {
            MockHttpServletRequest request = requestWithBearer(VALID_TOKEN);
            MockHttpServletResponse response = new MockHttpServletResponse();

            when(jwtService.extractAccessTokenUserId(VALID_TOKEN)).thenReturn(USER_ID);
            when(customUserDetailService.loadByUserId(USER_ID))
                .thenThrow(new ResourceNotFoundException("User not found"));

            filter.doFilterInternal(request, response, filterChain);

            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
            verify(filterChain).doFilter(request, response);
        }
    }

    // ======================== PATH MATCHING ========================

    @Nested
    @DisplayName("Path matching")
    class PathMatching {

        @Test
        @DisplayName("should skip /mcp requests — Agent Token filter owns them")
        void shouldSkipMcpRequests() {
            assertThat(filter.shouldNotFilter(new MockHttpServletRequest("POST", "/mcp"))).isTrue();
            assertThat(filter.shouldNotFilter(new MockHttpServletRequest("GET", "/mcp/"))).isTrue();
        }

        @Test
        @DisplayName("should process non-MCP requests")
        void shouldProcessNonMcpRequests() {
            assertThat(filter.shouldNotFilter(new MockHttpServletRequest("GET", "/decks"))).isFalse();
            assertThat(filter.shouldNotFilter(new MockHttpServletRequest("GET", "/mcp-evil"))).isFalse();
        }
    }
}
