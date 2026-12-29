package com.cards.api.security;

import com.cards.api.dto.SecurityUser;
import com.cards.api.service.CustomUserDetailService;
import com.cards.api.service.JwtService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.jspecify.annotations.NonNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private final JwtService jwtService;
    private final CustomUserDetailService customUserDetailService;

    private static final Logger log = LoggerFactory.getLogger(JwtAuthenticationFilter.class);

    public JwtAuthenticationFilter(
        JwtService jwtService,
        CustomUserDetailService customUserDetailService
    ) {
        this.jwtService = jwtService;
        this.customUserDetailService = customUserDetailService;
    }

    /**
     * Skips MCP traffic ({@code /mcp/**}): those requests authenticate exclusively with Agent
     * Tokens, handled by {@link AgentTokenAuthenticationFilter}. JWTs must not grant MCP access.
     */
    @Override
    protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
        return McpPaths.isMcpPath(request);
    }

    @Override
    protected void doFilterInternal(
        @NonNull HttpServletRequest request,
        @NonNull HttpServletResponse response,
        @NonNull FilterChain filterChain
    ) throws ServletException, IOException {

        final String authHeader = request.getHeader("Authorization");

        if (authHeader != null && authHeader.startsWith("Bearer ") && !authHeader.substring(7).isBlank()
                && SecurityContextHolder.getContext().getAuthentication() == null) {
            final String jwt = authHeader.substring(7);
            try {
                final Long userId = jwtService.extractAccessTokenUserId(jwt);

                if (userId != null) {
                    SecurityUser userDetails = customUserDetailService.loadByUserId(userId);

                    if (userId.equals(userDetails.userId())) {
                        UsernamePasswordAuthenticationToken authToken = new UsernamePasswordAuthenticationToken(
                            userDetails, null, userDetails.getAuthorities()
                        );
                        authToken.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                        SecurityContextHolder.getContext().setAuthentication(authToken);
                    }
                }
            } catch (Exception ex) {
                SecurityContextHolder.clearContext();
                log.debug("Ignoring invalid bearer token for {}: {}", request.getRequestURI(), ex.getMessage());
            }
        }

        filterChain.doFilter(request, response);
    }
}
