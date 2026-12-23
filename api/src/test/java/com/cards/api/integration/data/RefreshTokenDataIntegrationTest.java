package com.cards.api.integration.data;

import com.cards.api.config.AuditConfig;
import com.cards.api.entity.RefreshToken;
import com.cards.api.entity.User;
import com.cards.api.infraestructure.config.JpaTestConfig;
import com.cards.api.infraestructure.mother.UserMother;
import com.cards.api.integration.TestcontainersConfig;
import com.cards.api.repo.RefreshTokenRepository;
import com.cards.api.repo.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest
@Import({TestcontainersConfig.class, AuditConfig.class, JpaTestConfig.class})
@DisplayName("RefreshToken persistence")
class RefreshTokenDataIntegrationTest {

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TestEntityManager entityManager;

    @BeforeEach
    void setUp() {
        refreshTokenRepository.deleteAllInBatch();
        userRepository.deleteAllInBatch();
    }

    private User createUser() {
        long suffix = System.nanoTime();
        return userRepository.save(UserMother.createMinimal(
                UserMother.uniqueUsername("refresh_owner", suffix),
                UserMother.uniqueEmail("refresh_owner", suffix)
        ));
    }

    private RefreshToken newToken(User user, UUID familyId, String tokenHash, Instant expiresAt) {
        return new RefreshToken(familyId, user.getId(), tokenHash, expiresAt);
    }

    @Nested
    @DisplayName("schema and constraints")
    class Schema {

        @Test
        @DisplayName("should persist refresh token and find it by token hash")
        void shouldPersistAndFindByTokenHash() {
            User user = createUser();
            UUID familyId = UUID.randomUUID();
            RefreshToken saved = refreshTokenRepository.saveAndFlush(
                    newToken(user, familyId, "hash-1", Instant.now().plus(7, ChronoUnit.DAYS)));

            entityManager.clear();

            RefreshToken found = refreshTokenRepository.findByTokenHash("hash-1").orElseThrow();
            assertThat(found.getId()).isEqualTo(saved.getId());
            assertThat(found.getFamilyId()).isEqualTo(familyId);
            assertThat(found.getUserId()).isEqualTo(user.getId());
            assertThat(found.getRevokedAt()).isNull();
        }

        @Test
        @DisplayName("should enforce unique token hash")
        void shouldEnforceUniqueTokenHash() {
            User user = createUser();
            Instant expiresAt = Instant.now().plus(7, ChronoUnit.DAYS);
            refreshTokenRepository.saveAndFlush(newToken(user, UUID.randomUUID(), "duplicate-hash", expiresAt));

            assertThatThrownBy(() -> refreshTokenRepository.saveAndFlush(
                    newToken(user, UUID.randomUUID(), "duplicate-hash", expiresAt)))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }

        @Test
        @DisplayName("should cascade delete refresh tokens when user is deleted")
        void shouldCascadeDeleteOnUserDeletion() {
            User user = createUser();
            RefreshToken token = refreshTokenRepository.saveAndFlush(
                    newToken(user, UUID.randomUUID(), "hash-cascade", Instant.now().plus(7, ChronoUnit.DAYS)));
            entityManager.flush();

            userRepository.bulkDeleteById(user.getId());
            entityManager.flush();
            entityManager.clear();

            assertThat(refreshTokenRepository.findById(token.getId())).isEmpty();
        }
    }

    @Nested
    @DisplayName("bulk revocation queries")
    class RevocationQueries {

        @Test
        @DisplayName("revokeFamily should revoke only tokens of the given family")
        void revokeFamilyShouldOnlyTouchGivenFamily() {
            User user = createUser();
            UUID familyA = UUID.randomUUID();
            UUID familyB = UUID.randomUUID();
            Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
            Instant expiresAt = now.plus(7, ChronoUnit.DAYS);

            RefreshToken a1 = refreshTokenRepository.saveAndFlush(newToken(user, familyA, "family-a-1", expiresAt));
            RefreshToken a2 = refreshTokenRepository.saveAndFlush(newToken(user, familyA, "family-a-2", expiresAt));
            RefreshToken b1 = refreshTokenRepository.saveAndFlush(newToken(user, familyB, "family-b-1", expiresAt));
            entityManager.flush();

            int updated = refreshTokenRepository.revokeFamily(familyA, now);
            entityManager.clear();

            assertThat(updated).isEqualTo(2);
            assertThat(refreshTokenRepository.findById(a1.getId()).orElseThrow().getRevokedAt()).isEqualTo(now);
            assertThat(refreshTokenRepository.findById(a2.getId()).orElseThrow().getRevokedAt()).isEqualTo(now);
            assertThat(refreshTokenRepository.findById(b1.getId()).orElseThrow().getRevokedAt()).isNull();
        }

        @Test
        @DisplayName("revokeAllByUserId should only revoke tokens of that user")
        void revokeAllByUserIdShouldOnlyTouchGivenUser() {
            User user1 = createUser();
            User user2 = createUser();
            Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
            Instant expiresAt = now.plus(7, ChronoUnit.DAYS);

            RefreshToken t1 = refreshTokenRepository.saveAndFlush(newToken(user1, UUID.randomUUID(), "u1-token", expiresAt));
            RefreshToken t2 = refreshTokenRepository.saveAndFlush(newToken(user2, UUID.randomUUID(), "u2-token", expiresAt));
            entityManager.flush();

            int updated = refreshTokenRepository.revokeAllByUserId(user1.getId(), now);
            entityManager.clear();

            assertThat(updated).isEqualTo(1);
            assertThat(refreshTokenRepository.findById(t1.getId()).orElseThrow().getRevokedAt()).isEqualTo(now);
            assertThat(refreshTokenRepository.findById(t2.getId()).orElseThrow().getRevokedAt()).isNull();
        }

        @Test
        @DisplayName("deleteOld should delete rows expired or revoked before the threshold")
        void deleteOldShouldRemoveOnlyRowsBeforeThreshold() {
            User user = createUser();
            Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
            Instant threshold = now.minus(15, ChronoUnit.DAYS);

            RefreshToken oldExpired = refreshTokenRepository.saveAndFlush(
                    newToken(user, UUID.randomUUID(), "old-expired", now.minus(16, ChronoUnit.DAYS)));
            RefreshToken oldRevoked = newToken(user, UUID.randomUUID(), "old-revoked", now.plus(7, ChronoUnit.DAYS));
            oldRevoked.setRevokedAt(now.minus(16, ChronoUnit.DAYS));
            oldRevoked = refreshTokenRepository.saveAndFlush(oldRevoked);
            RefreshToken recentExpired = refreshTokenRepository.saveAndFlush(
                    newToken(user, UUID.randomUUID(), "recent-expired", now.minus(10, ChronoUnit.DAYS)));
            RefreshToken active = refreshTokenRepository.saveAndFlush(
                    newToken(user, UUID.randomUUID(), "active", now.plus(7, ChronoUnit.DAYS)));
            entityManager.flush();

            int deleted = refreshTokenRepository.deleteOld(threshold);
            entityManager.clear();

            assertThat(deleted).isEqualTo(2);
            assertThat(refreshTokenRepository.findById(oldExpired.getId())).isEmpty();
            assertThat(refreshTokenRepository.findById(oldRevoked.getId())).isEmpty();
            assertThat(refreshTokenRepository.findById(recentExpired.getId())).isPresent();
            assertThat(refreshTokenRepository.findById(active.getId())).isPresent();
        }
    }
}
