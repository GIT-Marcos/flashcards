package com.cards.api.integration.data;

import com.cards.api.config.AuditConfig;
import com.cards.api.entity.AgentToken;
import com.cards.api.entity.User;
import com.cards.api.infraestructure.config.JpaTestConfig;
import com.cards.api.infraestructure.mother.UserMother;
import com.cards.api.integration.TestcontainersConfig;
import com.cards.api.repo.AgentTokenRepository;
import com.cards.api.repo.UserRepository;
import com.cards.api.service.AgentTokenService;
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
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DataJpaTest
@Import({TestcontainersConfig.class, AuditConfig.class, JpaTestConfig.class})
@DisplayName("AgentToken persistence")
class AgentTokenDataIntegrationTest {

    @Autowired
    private AgentTokenRepository agentTokenRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TestEntityManager entityManager;

    @BeforeEach
    void setUp() {
        agentTokenRepository.deleteAllInBatch();
        userRepository.deleteAllInBatch();
    }

    private User createUser() {
        long suffix = System.nanoTime();
        return userRepository.save(UserMother.createMinimal(
                UserMother.uniqueUsername("agent_owner", suffix),
                UserMother.uniqueEmail("agent_owner", suffix)
        ));
    }

    private AgentToken newToken(User user, String name, String tokenHash) {
        return new AgentToken(user.getId(), name, tokenHash);
    }

    @Nested
    @DisplayName("schema and constraints")
    class Schema {

        @Test
        @DisplayName("should persist agent token with nullable last-used and revoked timestamps")
        void shouldPersistAgentToken() {
            User user = createUser();
            AgentToken saved = agentTokenRepository.saveAndFlush(
                    newToken(user, "my-agent", "hash-1"));

            entityManager.clear();

            AgentToken found = agentTokenRepository.findById(saved.getId()).orElseThrow();
            assertThat(found.getId()).isEqualTo(saved.getId());
            assertThat(found.getUserId()).isEqualTo(user.getId());
            assertThat(found.getName()).isEqualTo("my-agent");
            assertThat(found.getTokenHash()).isEqualTo("hash-1");
            assertThat(found.getLastUsedAt()).isNull();
            assertThat(found.getRevokedAt()).isNull();
            assertThat(found.getCreatedAt()).isNotNull();
        }

        @Test
        @DisplayName("should enforce unique token hash")
        void shouldEnforceUniqueTokenHash() {
            User user = createUser();
            agentTokenRepository.saveAndFlush(newToken(user, "first", "duplicate-hash"));

            assertThatThrownBy(() -> agentTokenRepository.saveAndFlush(
                    newToken(user, "second", "duplicate-hash")))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }

        @Test
        @DisplayName("should cascade delete agent tokens when user is deleted")
        void shouldCascadeDeleteOnUserDeletion() {
            User user = createUser();
            AgentToken token = agentTokenRepository.saveAndFlush(
                    newToken(user, "my-agent", "hash-cascade"));
            entityManager.flush();

            userRepository.bulkDeleteById(user.getId());
            entityManager.flush();
            entityManager.clear();

            assertThat(agentTokenRepository.findById(token.getId())).isEmpty();
        }
    }

    @Nested
    @DisplayName("lifecycle queries")
    class LifecycleQueries {

        private Instant now() {
            return Instant.now().truncatedTo(ChronoUnit.MICROS);
        }

        @Test
        @DisplayName("countByUserIdAndRevokedAtIsNull should count only active tokens of the user")
        void countShouldIgnoreRevokedAndForeignTokens() {
            User user = createUser();
            User otherUser = createUser();
            agentTokenRepository.saveAndFlush(newToken(user, "active", "hash-a"));
            AgentToken revoked = newToken(user, "revoked", "hash-b");
            revoked.setRevokedAt(now());
            agentTokenRepository.saveAndFlush(revoked);
            agentTokenRepository.saveAndFlush(newToken(otherUser, "foreign-active", "hash-c"));

            assertThat(agentTokenRepository.countByUserIdAndRevokedAtIsNull(user.getId()))
                    .isEqualTo(1);
            assertThat(agentTokenRepository.countByUserIdAndRevokedAtIsNull(otherUser.getId()))
                    .isEqualTo(1);
        }

        @Test
        @DisplayName("findByUserIdAndRevokedAtIsNullOrderByIdAsc should list only active tokens in insertion order")
        void listShouldReturnOnlyActiveTokensInOrder() {
            User user = createUser();
            AgentToken first = agentTokenRepository.saveAndFlush(newToken(user, "first", "hash-a"));
            AgentToken second = agentTokenRepository.saveAndFlush(newToken(user, "second", "hash-b"));
            AgentToken third = agentTokenRepository.saveAndFlush(newToken(user, "third", "hash-c"));
            AgentToken revoked = newToken(user, "revoked", "hash-d");
            revoked.setRevokedAt(now());
            agentTokenRepository.saveAndFlush(revoked);
            User otherUser = createUser();
            agentTokenRepository.saveAndFlush(newToken(otherUser, "foreign-active", "hash-e"));

            List<AgentToken> result = agentTokenRepository
                    .findByUserIdAndRevokedAtIsNullOrderByIdAsc(user.getId());

            assertThat(result).extracting(AgentToken::getId)
                    .containsExactly(first.getId(), second.getId(), third.getId());
        }

        @Test
        @DisplayName("findByIdAndUserId should only resolve the owner's token")
        void findByIdAndUserIdShouldScopeToOwner() {
            User user = createUser();
            User otherUser = createUser();
            AgentToken mine = agentTokenRepository.saveAndFlush(newToken(user, "mine", "hash-a"));
            agentTokenRepository.saveAndFlush(newToken(otherUser, "theirs", "hash-b"));

            assertThat(agentTokenRepository.findByIdAndUserId(mine.getId(), user.getId()))
                    .isPresent();
            assertThat(agentTokenRepository.findByIdAndUserId(mine.getId(), otherUser.getId()))
                    .isEmpty();
            assertThat(agentTokenRepository.findByIdAndUserId(999_999L, user.getId()))
                    .isEmpty();
        }

        @Test
        @DisplayName("updateLastUsedAtIfStale writes once and skips within the throttle window")
        void lastUsedUpdateIsThrottled() {
            User user = createUser();
            AgentToken token = agentTokenRepository.saveAndFlush(newToken(user, "used", "hash-used"));
            Instant t0 = now();
            Instant threshold = t0.minus(AgentTokenService.LAST_USED_AT_THROTTLE);

            int first = agentTokenRepository.updateLastUsedAtIfStale(token.getId(), t0, threshold);
            entityManager.flush();
            entityManager.clear();
            assertThat(first).isEqualTo(1);
            assertThat(agentTokenRepository.findById(token.getId()).orElseThrow().getLastUsedAt())
                    .isEqualTo(t0);

            Instant t1 = t0.plusSeconds(30);
            int withinWindow = agentTokenRepository.updateLastUsedAtIfStale(
                    token.getId(), t1, t1.minus(AgentTokenService.LAST_USED_AT_THROTTLE));
            assertThat(withinWindow).isZero();

            Instant t2 = t0.plusSeconds(61);
            int afterWindow = agentTokenRepository.updateLastUsedAtIfStale(
                    token.getId(), t2, t2.minus(AgentTokenService.LAST_USED_AT_THROTTLE));
            entityManager.flush();
            entityManager.clear();
            assertThat(afterWindow).isEqualTo(1);
            assertThat(agentTokenRepository.findById(token.getId()).orElseThrow().getLastUsedAt())
                    .isEqualTo(t2);
        }

        @Test
        @DisplayName("findByUserIdForUpdate should return the user's rows to serialize concurrent creates")
        void findByUserIdForUpdateShouldReturnUserRows() {
            User user = createUser();
            User otherUser = createUser();
            AgentToken first = agentTokenRepository.saveAndFlush(newToken(user, "first", "hash-a"));
            AgentToken second = agentTokenRepository.saveAndFlush(newToken(user, "second", "hash-b"));
            agentTokenRepository.saveAndFlush(newToken(otherUser, "theirs", "hash-c"));

            List<AgentToken> locked = agentTokenRepository.findByUserIdForUpdate(user.getId());

            assertThat(locked).extracting(AgentToken::getId)
                    .containsExactlyInAnyOrder(first.getId(), second.getId());
        }
    }
}
