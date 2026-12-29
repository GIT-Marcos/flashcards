package com.cards.api.security;

import com.cards.api.config.ApplicationConfig;
import com.cards.api.controller.auth.AuthController;
import com.cards.api.dto.response.AuthResponse;
import com.cards.api.infraestructure.config.Config;
import com.cards.api.service.AuthService;
import com.cards.api.service.CustomUserDetailService;
import com.cards.api.service.JwtService;
import com.cards.api.repo.AgentTokenRepository;
import com.cards.api.repo.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@WebMvcTest(AuthController.class)
@Import({SecurityConfig.class, ApplicationConfig.class, Config.class})
@TestPropertySource(properties = {
    "rate-limiter.auth.login.capacity=1",
    "rate-limiter.auth.login.refill-tokens=1",
    "rate-limiter.auth.login.refill-period=60s"
})
@DisplayName("RateLimitingFilter — 429 response")
class RateLimitingFilterIntegrationTest {

    @Autowired
    private MockMvcTester mvc;

    @MockitoBean
    private AuthService authService;
    @MockitoBean
    private JwtService jwtService;
    @MockitoBean
    private AgentTokenRepository agentTokenRepository;
    @MockitoBean
    private CustomUserDetailService customUserDetailService;
    @MockitoBean
    private UserRepository userRepository;

    @Test
    @DisplayName("should write 429 ProblemDetail + Retry-After after exceeding the bucket")
    void shouldReturn429WithRetryAfter() {
        when(authService.login(any(), any())).thenReturn(new AuthResponse("access-token", "refresh-token", "testuser"));

        var first = assertThat(mvc.post().uri("/auth/login")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {
                    "username": "testuser",
                    "password": "Str0ngP@ss!"
                }
                """));
        first.hasStatusOk();

        var second = assertThat(mvc.post().uri("/auth/login")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {
                    "username": "testuser",
                    "password": "Str0ngP@ss!"
                }
                """));
        second.hasStatus(HttpStatus.TOO_MANY_REQUESTS);
        second.headers().hasHeaderSatisfying("Retry-After", values ->
            assertThat(values).anyMatch(v -> v.contains("60")));
        second.bodyJson().extractingPath("$.title").asString().isEqualTo("Too Many Requests");
        second.bodyJson().extractingPath("$.detail").asString().contains("Too many requests");
        second.bodyJson().extractingPath("$.instance").asString().isEqualTo("/auth/login");
        second.bodyJson().extractingPath("$.type").asString()
            .isEqualTo("https://developer.mozilla.org/en-US/docs/Web/HTTP/Reference/Status/429");
    }
}
