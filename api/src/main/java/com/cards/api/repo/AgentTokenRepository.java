package com.cards.api.repo;

import com.cards.api.entity.AgentToken;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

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
}
