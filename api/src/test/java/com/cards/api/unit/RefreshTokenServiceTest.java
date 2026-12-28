package com.cards.api.unit;

import com.cards.api.config.properties.ApplicationProperties;
import com.cards.api.entity.RefreshToken;
import com.cards.api.repo.RefreshTokenRepository;
import com.cards.api.service.RefreshTokenService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("RefreshTokenService")
class RefreshTokenServiceTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    private static final long REFRESH_EXPIRATION_MS = 604_800_000L; // 7 days

    @Mock
    private RefreshTokenRepository refreshTokenRepository;

    private RefreshTokenService service;

    @BeforeEach
    void setUp() {
        ApplicationProperties properties = new ApplicationProperties();
        properties.getSecurity().getJwt().getRefreshToken().setExpiration(REFRESH_EXPIRATION_MS);
        Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
        service = new RefreshTokenService(refreshTokenRepository, properties, clock);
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

    // ======================== CREATE SESSION ========================

    @Nested
    @DisplayName("createSession")
    class CreateSession {

        @Test
        @DisplayName("should persist only the SHA-256 hash of the opaque token with 7-day expiry")
        void shouldCreateSessionWithHashedToken() {
            RefreshTokenService.IssuedRefreshToken issued = service.createSession(1L);

            assertThat(issued.userId()).isEqualTo(1L);
            assertThat(issued.rawToken()).isNotBlank();
            assertThat(issued.rawToken()).hasSize(43); // 32 bytes base64url without padding

            ArgumentCaptor<RefreshToken> captor = ArgumentCaptor.forClass(RefreshToken.class);
            verify(refreshTokenRepository).save(captor.capture());

            RefreshToken saved = captor.getValue();
            assertThat(saved.getFamilyId()).isNotNull();
            assertThat(saved.getUserId()).isEqualTo(1L);
            assertThat(saved.getTokenHash()).isEqualTo(sha256Hex(issued.rawToken()));
            assertThat(saved.getTokenHash()).isNotEqualTo(issued.rawToken());
            assertThat(saved.getExpiresAt()).isEqualTo(NOW.plusMillis(REFRESH_EXPIRATION_MS));
            assertThat(saved.getRevokedAt()).isNull();
        }
    }

    // ======================== ROTATE ========================

    @Nested
    @DisplayName("rotate")
    class Rotate {

        @Test
        @DisplayName("should revoke presented token and issue a new one in the same family")
        void shouldRotateToken() {
            UUID familyId = UUID.randomUUID();
            RefreshToken current = new RefreshToken(familyId, 1L, sha256Hex("old-token"), NOW.plusSeconds(3600));

            when(refreshTokenRepository.findByTokenHashForUpdate(sha256Hex("old-token")))
                    .thenReturn(Optional.of(current));
            when(refreshTokenRepository.save(any(RefreshToken.class)))
                    .thenAnswer(invocation -> invocation.getArgument(0));

            Optional<RefreshTokenService.IssuedRefreshToken> result = service.rotate("old-token");

            assertThat(result).isPresent();
            RefreshTokenService.IssuedRefreshToken issued = result.get();
            assertThat(issued.userId()).isEqualTo(1L);
            assertThat(issued.rawToken()).isNotEqualTo("old-token");
            assertThat(current.getRevokedAt()).isEqualTo(NOW);

            ArgumentCaptor<RefreshToken> captor = ArgumentCaptor.forClass(RefreshToken.class);
            verify(refreshTokenRepository, times(2)).save(captor.capture());
            RefreshToken next = captor.getAllValues().get(0);
            assertThat(next.getFamilyId()).isEqualTo(familyId);
            assertThat(next.getUserId()).isEqualTo(1L);
            assertThat(next.getTokenHash()).isEqualTo(sha256Hex(issued.rawToken()));
            assertThat(next.getExpiresAt()).isEqualTo(NOW.plusMillis(REFRESH_EXPIRATION_MS));
            assertThat(next.getRevokedAt()).isNull();
            assertThat(captor.getAllValues().get(1)).isSameAs(current);
        }

        @Test
        @DisplayName("should revoke the whole family and return empty when a revoked token is reused")
        void shouldRevokeFamilyOnReuse() {
            UUID familyId = UUID.randomUUID();
            RefreshToken reused = new RefreshToken(familyId, 1L, sha256Hex("old-token"), NOW.plusSeconds(3600));
            reused.setRevokedAt(NOW.minusSeconds(10));

            when(refreshTokenRepository.findByTokenHashForUpdate(sha256Hex("old-token")))
                    .thenReturn(Optional.of(reused));
            when(refreshTokenRepository.revokeFamily(familyId, NOW)).thenReturn(2);

            Optional<RefreshTokenService.IssuedRefreshToken> result = service.rotate("old-token");

            assertThat(result).isEmpty();
            verify(refreshTokenRepository).revokeFamily(familyId, NOW);
            verify(refreshTokenRepository, never()).save(any());
        }

        @Test
        @DisplayName("should return empty when token is expired and not revoke family")
        void shouldReturnEmptyWhenExpired() {
            UUID familyId = UUID.randomUUID();
            RefreshToken expired = new RefreshToken(familyId, 1L, sha256Hex("expired"), NOW.minusSeconds(1));

            when(refreshTokenRepository.findByTokenHashForUpdate(sha256Hex("expired")))
                    .thenReturn(Optional.of(expired));

            assertThat(service.rotate("expired")).isEmpty();
            verify(refreshTokenRepository, never()).revokeFamily(any(), any());
            verify(refreshTokenRepository, never()).save(any());
        }

        @Test
        @DisplayName("should return empty when token is unknown")
        void shouldReturnEmptyWhenNotFound() {
            when(refreshTokenRepository.findByTokenHashForUpdate(sha256Hex("unknown")))
                    .thenReturn(Optional.empty());

            assertThat(service.rotate("unknown")).isEmpty();
            verify(refreshTokenRepository, never()).revokeFamily(any(), any());
        }

        @Test
        @DisplayName("should return empty without repository calls when token is blank")
        void shouldReturnEmptyWhenBlank() {
            assertThat(service.rotate(" ")).isEmpty();
            verifyNoInteractions(refreshTokenRepository);
        }
    }

    // ======================== LOGOUT / REVOKE ALL ========================

    @Nested
    @DisplayName("revocation")
    class Revocation {

        @Test
        @DisplayName("logout should revoke only the family of the presented token")
        void logoutShouldRevokeCurrentFamily() {
            UUID familyId = UUID.randomUUID();
            RefreshToken token = new RefreshToken(familyId, 1L, sha256Hex("raw-token"), NOW.plusSeconds(60));
            when(refreshTokenRepository.findByTokenHash(sha256Hex("raw-token"))).thenReturn(Optional.of(token));

            service.logout("raw-token");

            verify(refreshTokenRepository).revokeFamily(familyId, NOW);
            verify(refreshTokenRepository, never()).revokeAllByUserId(any(), any());
        }

        @Test
        @DisplayName("logout with null or blank token should be a no-op")
        void logoutShouldIgnoreBlankToken() {
            service.logout(null);
            service.logout(" ");

            verifyNoInteractions(refreshTokenRepository);
        }

        @Test
        @DisplayName("revokeAllForUser should revoke all active tokens of the user")
        void revokeAllForUserShouldDelegate() {
            when(refreshTokenRepository.revokeAllByUserId(7L, NOW)).thenReturn(3);

            assertThat(service.revokeAllForUser(7L)).isEqualTo(3);
            verify(refreshTokenRepository).revokeAllByUserId(7L, NOW);
        }
    }

    // ======================== CLEANUP ========================

    @Nested
    @DisplayName("cleanupExpired")
    class Cleanup {

        @Test
        @DisplayName("should delete rows expired or revoked more than 15 days ago")
        void shouldDeleteRowsOlderThan15Days() {
            Instant threshold = NOW.minus(15, ChronoUnit.DAYS);
            when(refreshTokenRepository.deleteOld(threshold)).thenReturn(5);

            service.cleanupExpired();

            verify(refreshTokenRepository).deleteOld(threshold);
        }
    }
}
