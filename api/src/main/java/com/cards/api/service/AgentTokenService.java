package com.cards.api.service;

import com.cards.api.dto.response.AgentTokenCreatedResponse;
import com.cards.api.dto.response.AgentTokenResponse;
import com.cards.api.entity.AgentToken;
import com.cards.api.exception.ResourceNotFoundException;
import com.cards.api.exception.domain.AgentTokenLimitExceededException;
import com.cards.api.mapper.AgentTokenMapper;
import com.cards.api.repo.AgentTokenRepository;
import com.cards.api.util.Sha256Utils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

/**
 * Manages opaque, revocable Agent Tokens used by the user's AI agent (see ADR-0006).
 * <p>
 * Only the SHA-256 hash of each token is persisted; the raw value is returned once, in the
 * response of the creation call, and can never be retrieved afterwards. Revocation is manual
 * and is the only control over a token's lifetime (no expiry). At most 5 active tokens per user.
 */
@Service
public class AgentTokenService {

    /**
     * Identifiable prefix so agent tokens can be told apart from other credentials.
     */
    public static final String TOKEN_PREFIX = "fat_";

    /**
     * Credential-sprawl bound: at most 5 active (non-revoked) tokens per user.
     */
    public static final int MAX_ACTIVE_TOKENS_PER_USER = 5;

    private static final int TOKEN_BYTES = 32; // 256 bits

    /**
     * Minimum gap between {@code lastUsedAt} writes for the same token, to avoid write
     * amplification from busy agents (at most one write per minute per token).
     */
    public static final Duration LAST_USED_AT_THROTTLE = Duration.ofMinutes(1);

    private final AgentTokenRepository agentTokenRepository;
    private final AgentTokenMapper agentTokenMapper;
    private final Clock clock;
    private final SecureRandom secureRandom = new SecureRandom();

    public AgentTokenService(AgentTokenRepository agentTokenRepository,
                             AgentTokenMapper agentTokenMapper,
                             Clock clock) {
        this.agentTokenRepository = agentTokenRepository;
        this.agentTokenMapper = agentTokenMapper;
        this.clock = clock;
    }

    @Transactional
    public AgentTokenCreatedResponse create(Long userId, String name) {
        // Serialize concurrent creations of the same user before re-checking the cap,
        // so two simultaneous POSTs cannot both pass the count check.
        agentTokenRepository.findByUserIdForUpdate(userId);

        long activeTokens = agentTokenRepository.countByUserIdAndRevokedAtIsNull(userId);
        if (activeTokens >= MAX_ACTIVE_TOKENS_PER_USER) {
            throw new AgentTokenLimitExceededException(MAX_ACTIVE_TOKENS_PER_USER);
        }

        String rawToken = generateRawToken();
        AgentToken agentToken = agentTokenRepository.save(new AgentToken(userId, name, Sha256Utils.sha256Hex(rawToken)));
        return agentTokenMapper.toCreatedResponse(agentToken, rawToken);
    }

    @Transactional(readOnly = true)
    public List<AgentTokenResponse> list(Long userId) {
        return agentTokenRepository.findByUserIdAndRevokedAtIsNullOrderByIdAsc(userId).stream()
                .map(agentTokenMapper::toResponse)
                .toList();
    }

    @Transactional
    public void revoke(Long userId, Long tokenId) {
        AgentToken token = agentTokenRepository.findByIdAndUserId(tokenId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Agent token not found"));
        if (token.getRevokedAt() == null) {
            token.setRevokedAt(clock.instant());
            agentTokenRepository.save(token);
        }
    }

    /**
     * Records a successful authenticated tool call on the token, throttled to at most one write
     * per {@link #LAST_USED_AT_THROTTLE} per token (the repository applies the condition
     * atomically).
     */
    @Transactional
    public void touchLastUsed(Long tokenId) {
        Instant now = clock.instant();
        agentTokenRepository.updateLastUsedAtIfStale(
                tokenId, now, now.minus(LAST_USED_AT_THROTTLE));
    }

    private String generateRawToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        secureRandom.nextBytes(bytes);
        return TOKEN_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
