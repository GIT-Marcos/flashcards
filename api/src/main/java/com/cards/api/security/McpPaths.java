package com.cards.api.security;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Single source of truth for the MCP path boundary (ADR-0006). Both filters that divide the
 * request space on it — {@link JwtAuthenticationFilter} (skips) and
 * {@link AgentTokenAuthenticationFilter} (owns) — must agree, or MCP traffic could fall through
 * the gap between them.
 */
final class McpPaths {

    private McpPaths() {
    }

    /**
     * True for the MCP endpoint itself ({@code /mcp}) and anything under it ({@code /mcp/**});
     * false for every other path, including ones that merely start with the same text
     * (e.g. {@code /mcp-evil}).
     */
    static boolean isMcpPath(HttpServletRequest request) {
        String servletPath = request.getServletPath();
        String path = (servletPath == null || servletPath.isBlank()) ? request.getRequestURI() : servletPath;
        return path.equals("/mcp") || path.startsWith("/mcp/");
    }
}
