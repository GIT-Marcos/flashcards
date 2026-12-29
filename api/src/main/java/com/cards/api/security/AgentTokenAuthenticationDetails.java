package com.cards.api.security;

/**
 * Authentication details attached to an MCP request authenticated by an Agent Token.
 * Carries the token id so tool calls can update that token's {@code lastUsedAt}.
 */
public record AgentTokenAuthenticationDetails(Long tokenId) {
}
