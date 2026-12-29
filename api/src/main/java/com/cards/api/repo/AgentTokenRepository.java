package com.cards.api.repo;

import com.cards.api.entity.AgentToken;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public interface AgentTokenRepository extends JpaRepository<AgentToken, Long> {

    long countByUserIdAndRevokedAtIsNull(Long userId);

    List<AgentToken> findByUserIdAndRevokedAtIsNullOrderByIdAsc(Long userId);

    Optional<AgentToken> findByIdAndUserId(Long id, Long userId);

    /**
     * Locks all the user's agent token rows so concurrent creations serialize before the
     * active-token cap is re-checked (same pattern as refresh token rotation).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM AgentToken t WHERE t.userId = :userId")
    List<AgentToken> findByUserIdForUpdate(@Param("userId") Long userId);

    /**
     * Finds an agent token by its SHA-256 hash — the only lookup the MCP Bearer filter needs
     * (the raw token never reaches the database).
     */
    Optional<AgentToken> findByTokenHash(String tokenHash);

    /**
     * Throttled {@code lastUsedAt} bump: only writes when the token was never used or its last
     * use is older than {@code threshold} (at most one write per minute per token), so tool
     * calls never amplify DB writes. The condition is evaluated atomically by the database.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE AgentToken t
            SET t.lastUsedAt = :now
            WHERE t.id = :tokenId
              AND t.revokedAt IS NULL
              AND (t.lastUsedAt IS NULL OR t.lastUsedAt < :threshold)
            """)
    int updateLastUsedAtIfStale(@Param("tokenId") Long tokenId,
                                @Param("now") Instant now,
                                @Param("threshold") Instant threshold);
}
