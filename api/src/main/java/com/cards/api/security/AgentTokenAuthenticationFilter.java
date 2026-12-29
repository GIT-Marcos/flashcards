package com.cards.api.security;

import com.cards.api.dto.SecurityUser;
import com.cards.api.entity.AgentToken;
import com.cards.api.repo.AgentTokenRepository;
import com.cards.api.service.AgentTokenService;
import com.cards.api.service.CustomUserDetailService;
import com.cards.api.util.Sha256Utils;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.jspecify.annotations.NonNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URI;
import java.util.Optional;

/**
 * Authenticates MCP traffic ({@code /mcp/**}) with the user's Agent Token (ADR-0006), sent as
 * {@code Authorization: Bearer}. The opaque token is SHA-256-hashed and looked up directly —
 * the JWT filter does not process this path, so MCP access is exclusively by Agent Token.
 * <p>
 * Rejections are written here as 401 {@link ProblemDetail} responses, before any tool can run:
 * missing header, malformed token, unknown token and revoked token all get a clear answer.
 * On success the owner's {@link SecurityUser} is left in the {@link SecurityContextHolder} so
 * the MCP tools resolve the acting user from it.
 */
@Component
public class AgentTokenAuthenticationFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(AgentTokenAuthenticationFilter.class);
    private static final String BEARER_PREFIX = "Bearer ";
    private static final String UNAUTHORIZED_TYPE =
        "https://developer.mozilla.org/en-US/docs/Web/HTTP/Reference/Status/401";

    private final AgentTokenRepository agentTokenRepository;
    private final CustomUserDetailService customUserDetailService;
    private final ObjectMapper objectMapper;

    public AgentTokenAuthenticationFilter(AgentTokenRepository agentTokenRepository,
                                          CustomUserDetailService customUserDetailService,
                                          ObjectMapper objectMapper) {
        this.agentTokenRepository = agentTokenRepository;
        this.customUserDetailService = customUserDetailService;
        this.objectMapper = objectMapper;
    }

    @Override
    protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
        return !McpPaths.isMcpPath(request);
    }

    @Override
    protected void doFilterInternal(
        @NonNull HttpServletRequest request,
        @NonNull HttpServletResponse response,
        @NonNull FilterChain filterChain
    ) throws ServletException, IOException {

        if (SecurityContextHolder.getContext().getAuthentication() == null) {
            Optional<AuthenticatedAgent> authenticated = authenticate(request, response);
            if (authenticated.isEmpty()) {
                return; // 401 already written
            }
            SecurityUser user = authenticated.get().user();
            UsernamePasswordAuthenticationToken authToken = new UsernamePasswordAuthenticationToken(
                user, null, user.getAuthorities());
            authToken.setDetails(new AgentTokenAuthenticationDetails(authenticated.get().tokenId()));
            SecurityContextHolder.getContext().setAuthentication(authToken);
        }

        filterChain.doFilter(request, response);
    }

    private record AuthenticatedAgent(SecurityUser user, Long tokenId) {
    }

    /**
     * Resolves the {@link SecurityUser} owning the presented Agent Token (plus the token id so
     * tool calls can touch its {@code lastUsedAt}), writing the clear 401 ProblemDetail itself
     * when the request carries no usable token.
     */
    private Optional<AuthenticatedAgent> authenticate(HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        String header = request.getHeader("Authorization");

        if (header == null || header.isBlank()) {
            reject(request, response, "Agent Token Required",
                "Missing Authorization header. Send your agent token as 'Authorization: Bearer <agent token>'.");
            return Optional.empty();
        }

        if (!header.startsWith(BEARER_PREFIX) || header.substring(BEARER_PREFIX.length()).isBlank()) {
            reject(request, response, "Invalid Agent Token",
                "The agent token is malformed. Send it as 'Authorization: Bearer <agent token>'.");
            return Optional.empty();
        }

        String rawToken = header.substring(BEARER_PREFIX.length()).trim();
        if (!rawToken.startsWith(AgentTokenService.TOKEN_PREFIX)
                || rawToken.length() <= AgentTokenService.TOKEN_PREFIX.length()) {
            reject(request, response, "Invalid Agent Token",
                "The agent token is malformed. Send it as 'Authorization: Bearer <agent token>'.");
            return Optional.empty();
        }

        Optional<AgentToken> token =
            agentTokenRepository.findByTokenHash(Sha256Utils.sha256Hex(rawToken));
        if (token.isEmpty() || token.get().getRevokedAt() != null) {
            reject(request, response, "Invalid Agent Token",
                "The agent token is unknown or has been revoked. Create a new one in the app settings.");
            return Optional.empty();
        }

        try {
            SecurityUser user = customUserDetailService.loadByUserId(token.get().getUserId());
            return Optional.of(new AuthenticatedAgent(user, token.get().getId()));
        } catch (Exception ex) {
            log.debug("Agent token {} cannot resolve its owner: {}", token.get().getId(), ex.getMessage());
            reject(request, response, "Invalid Agent Token",
                "The agent token is unknown or has been revoked. Create a new one in the app settings.");
            return Optional.empty();
        }
    }

    private void reject(HttpServletRequest request, HttpServletResponse response,
                        String title, String detail) throws IOException {
        log.debug("Rejecting MCP request to {}: {}", pathOf(request), title);
        ProblemDetailWriter.write(objectMapper, request, response, HttpStatus.UNAUTHORIZED,
            title, detail, URI.create(UNAUTHORIZED_TYPE));
    }

    private String pathOf(HttpServletRequest request) {
        String servletPath = request.getServletPath();
        return (servletPath == null || servletPath.isBlank()) ? request.getRequestURI() : servletPath;
    }
}
