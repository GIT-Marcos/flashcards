package com.cards.api.unit;

import com.cards.api.dto.response.AgentTokenCreatedResponse;
import com.cards.api.dto.response.AgentTokenResponse;
import com.cards.api.entity.AgentToken;
import com.cards.api.exception.ResourceNotFoundException;
import com.cards.api.exception.domain.AgentTokenLimitExceededException;
import com.cards.api.mapper.AgentTokenMapper;
import com.cards.api.repo.AgentTokenRepository;
import com.cards.api.service.AgentTokenService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("AgentTokenService")
class AgentTokenServiceTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    @Mock
    private AgentTokenRepository agentTokenRepository;

    private AgentTokenService service;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        service = new AgentTokenService(agentTokenRepository, new AgentTokenMapper(), clock);
    }

    private String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ======================== CREATE ========================

    @Nested
    @DisplayName("create")
    class Create {

        @Test
        @DisplayName("should issue a prefixed opaque token and persist only its SHA-256 hash")
        void shouldIssuePrefixedTokenAndPersistOnlyHash() {
            when(agentTokenRepository.save(any(AgentToken.class)))
                    .thenAnswer(invocation -> invocation.getArgument(0));

            AgentTokenCreatedResponse response = service.create(1L, "my-agent");

            assertThat(response.token()).startsWith(AgentTokenService.TOKEN_PREFIX);
            // 32 random bytes base64url without padding + prefix
            assertThat(response.token()).hasSize(47);
            assertThat(response.token().substring(AgentTokenService.TOKEN_PREFIX.length())).doesNotContain("=");

            ArgumentCaptor<AgentToken> captor = ArgumentCaptor.forClass(AgentToken.class);
            verify(agentTokenRepository).save(captor.capture());

            AgentToken saved = captor.getValue();
            assertThat(saved.getUserId()).isEqualTo(1L);
            assertThat(saved.getName()).isEqualTo("my-agent");
            assertThat(saved.getTokenHash()).isEqualTo(sha256Hex(response.token()));
            assertThat(saved.getTokenHash()).isNotEqualTo(response.token());
            assertThat(saved.getTokenHash()).hasSize(64); // SHA-256 hex
            assertThat(saved.getRevokedAt()).isNull();
        }

        @Test
        @DisplayName("should generate a different raw token (and hash) on every call")
        void shouldGenerateUniqueTokens() {
            when(agentTokenRepository.save(any(AgentToken.class)))
                    .thenAnswer(invocation -> invocation.getArgument(0));

            AgentTokenCreatedResponse first = service.create(1L, "first");
            AgentTokenCreatedResponse second = service.create(1L, "second");

            assertThat(first.token()).isNotEqualTo(second.token());
            assertThat(sha256Hex(first.token())).isNotEqualTo(sha256Hex(second.token()));
        }
    }

    // ======================== ACTIVE TOKEN CAP ========================

    @Nested
    @DisplayName("active token cap")
    class ActiveTokenCap {

        @Test
        @DisplayName("should refuse the 6th active token with a 409 Conflict and not persist it")
        void shouldRefuseSixthActiveToken() {
            when(agentTokenRepository.countByUserIdAndRevokedAtIsNull(1L)).thenReturn(5L);

            assertThatThrownBy(() -> service.create(1L, "sixth"))
                    .isInstanceOf(AgentTokenLimitExceededException.class)
                    .extracting("status")
                    .isEqualTo(HttpStatus.CONFLICT);

            verify(agentTokenRepository, never()).save(any());
        }
    }

    // ======================== LIST ========================

    @Nested
    @DisplayName("list")
    class ListActive {

        @Test
        @DisplayName("should return only active tokens mapped without the token value")
        void shouldListOnlyActiveTokensWithoutValues() {
            AgentToken active = new AgentToken(1L, "active", "hash-a");
            when(agentTokenRepository.findByUserIdAndRevokedAtIsNullOrderByIdAsc(1L))
                    .thenReturn(List.of(active));

            List<AgentTokenResponse> result = service.list(1L);

            assertThat(result).hasSize(1);
            assertThat(result.getFirst().name()).isEqualTo("active");
        }

        @Test
        @DisplayName("should return an empty list when the user has no active tokens")
        void shouldReturnEmptyList() {
            when(agentTokenRepository.findByUserIdAndRevokedAtIsNullOrderByIdAsc(1L))
                    .thenReturn(List.of());

            assertThat(service.list(1L)).isEmpty();
        }
    }

    // ======================== TOUCH LAST USED ========================

    @Nested
    @DisplayName("touchLastUsed")
    class TouchLastUsed {

        @Test
        @DisplayName("should pass the 1-minute throttle threshold to the atomic conditional update")
        void shouldPassThrottleThreshold() {
            service.touchLastUsed(7L);

            verify(agentTokenRepository).updateLastUsedAtIfStale(
                    7L, NOW, NOW.minus(AgentTokenService.LAST_USED_AT_THROTTLE));
        }
    }

    // ======================== REVOKE ========================

    @Nested
    @DisplayName("revoke")
    class Revoke {

        @Test
        @DisplayName("should set revokedAt when the token belongs to the user and is active")
        void shouldRevokeActiveToken() {
            AgentToken token = new AgentToken(1L, "my-agent", "hash-a");
            when(agentTokenRepository.findByIdAndUserId(7L, 1L)).thenReturn(Optional.of(token));

            service.revoke(1L, 7L);

            assertThat(token.getRevokedAt()).isEqualTo(NOW);
            verify(agentTokenRepository).save(token);
        }

        @Test
        @DisplayName("should not update an already-revoked token")
        void shouldBeIdempotentForAlreadyRevokedToken() {
            Instant originalRevocation = NOW.minusSeconds(10);
            AgentToken token = new AgentToken(1L, "my-agent", "hash-a");
            token.setRevokedAt(originalRevocation);
            when(agentTokenRepository.findByIdAndUserId(7L, 1L)).thenReturn(Optional.of(token));

            service.revoke(1L, 7L);

            assertThat(token.getRevokedAt()).isEqualTo(originalRevocation);
            verify(agentTokenRepository, never()).save(any());
        }

        @Test
        @DisplayName("should throw 404 when token does not exist or belongs to another user")
        void shouldThrow404ForUnknownOrForeignToken() {
            when(agentTokenRepository.findByIdAndUserId(7L, 1L)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.revoke(1L, 7L))
                    .isInstanceOf(ResourceNotFoundException.class);
        }
    }
}
