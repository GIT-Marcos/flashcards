package com.cards.api.service;

import com.cards.api.config.properties.ApplicationProperties;
import com.cards.api.entity.RefreshToken;
import com.cards.api.repo.RefreshTokenRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

/**
 * Manages opaque, rotating refresh tokens grouped in session families.
 * <p>
 * Only the SHA-256 hash of each token is persisted. A refresh token is valid only while its row is
 * active (not revoked) and not expired. Each rotation revokes the presented row and inserts a new row
 * in the same family. Presenting an already-revoked token is treated as reuse and revokes the whole
 * family (strict reuse detection, no grace window).
 */
@Service
public class RefreshTokenService {

    private static final Logger log = LoggerFactory.getLogger(RefreshTokenService.class);

    private static final int TOKEN_BYTES = 32;
    private static final long CLEANUP_RETENTION_DAYS = 15;

    private final RefreshTokenRepository refreshTokenRepository;
    private final ApplicationProperties properties;
    private final Clock clock;
    private final SecureRandom secureRandom = new SecureRandom();

    public RefreshTokenService(RefreshTokenRepository refreshTokenRepository,
                               ApplicationProperties properties,
                               Clock clock) {
        this.refreshTokenRepository = refreshTokenRepository;
        this.properties = properties;
        this.clock = clock;
    }

    public record IssuedRefreshToken(Long userId, String rawToken) {
    }

    @Transactional
    public IssuedRefreshToken createSession(Long userId) {
        Instant now = clock.instant();
        String rawToken = generateRawToken();
        RefreshToken refreshToken = new RefreshToken(
                UUID.randomUUID(),
                userId,
                sha256Hex(rawToken),
                now.plusMillis(refreshExpirationMillis())
        );
        refreshTokenRepository.save(refreshToken);
        return new IssuedRefreshToken(userId, rawToken);
    }

    @Transactional
    public Optional<IssuedRefreshToken> rotate(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return Optional.empty();
        }

        Instant now = clock.instant();
        Optional<RefreshToken> found = refreshTokenRepository.findByTokenHashForUpdate(sha256Hex(rawToken));
        if (found.isEmpty()) {
            return Optional.empty();
        }

        RefreshToken current = found.get();

        if (current.getRevokedAt() != null) {
            int revoked = refreshTokenRepository.revokeFamily(current.getFamilyId(), now);
            log.warn("Refresh token reuse detected for user {}; revoked {} active token(s) in family {}",
                    current.getUserId(), revoked, current.getFamilyId());
            return Optional.empty();
        }

        if (!current.getExpiresAt().isAfter(now)) {
            return Optional.empty();
        }

        String newRawToken = generateRawToken();
        RefreshToken next = new RefreshToken(
                current.getFamilyId(),
                current.getUserId(),
                sha256Hex(newRawToken),
                now.plusMillis(refreshExpirationMillis())
        );
        refreshTokenRepository.save(next);

        current.setRevokedAt(now);
        refreshTokenRepository.save(current);

        return Optional.of(new IssuedRefreshToken(current.getUserId(), newRawToken));
    }

    @Transactional
    public void logout(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return;
        }
        refreshTokenRepository.findByTokenHash(sha256Hex(rawToken)).ifPresent(token ->
                refreshTokenRepository.revokeFamily(token.getFamilyId(), clock.instant())
        );
    }

    @Transactional
    public int revokeAllForUser(Long userId) {
        return refreshTokenRepository.revokeAllByUserId(userId, clock.instant());
    }

    @Scheduled(cron = "${application.security.refresh-token.cleanup-cron:0 0 3 * * *}")
    @Transactional
    public void cleanupExpired() {
        Instant threshold = clock.instant().minus(CLEANUP_RETENTION_DAYS, ChronoUnit.DAYS);
        int deleted = refreshTokenRepository.deleteOld(threshold);
        if (deleted > 0) {
            log.info("Deleted {} expired/revoked refresh token rows older than {} days",
                    deleted, CLEANUP_RETENTION_DAYS);
        }
    }

    private long refreshExpirationMillis() {
        return properties.getSecurity().getJwt().getRefreshToken().getExpiration();
    }

    private String generateRawToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
