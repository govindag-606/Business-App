package com.trading.app.repository

import com.trading.app.entity.party.Party
import com.trading.app.entity.party.PartyType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository
import jakarta.persistence.LockModeType

@Repository
interface PartyRepository extends JpaRepository<Party, Long> {
    List<Party> findByType(PartyType type)
    List<Party> findByNameContainingIgnoreCase(String name)

    /**
     * Find party by ID with pessimistic WRITE lock.
     * Prevents concurrent modifications to party's balance fields.
     * Use when updating advanceBalance, currentBalance, or party details.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Party p WHERE p.id = :id")
    Optional<Party> findByIdForUpdate(@Param("id") Long id)

    /**
     * Return the current tenant's walk-in party, if seeded. @TenantId filters by owner_user_id
     * automatically, so no explicit owner_user_id predicate is needed.
     */
    Optional<Party> findFirstByIsWalkInTrue()

    /**
     * Find all parties of a specific type (for party list views).
     * Returns all attributes without N+1 issues.
     */
    @Query("SELECT p FROM Party p WHERE p.type = :type ORDER BY p.name ASC")
    List<Party> findByTypeWithDetails(@Param("type") PartyType type)

    /**
     * Find parties by name pattern (for search/autocomplete).
     * Returns parties with matching names in ascending order.
     */
    @Query("SELECT p FROM Party p WHERE LOWER(p.name) LIKE LOWER(CONCAT('%', :namePattern, '%')) ORDER BY p.name ASC")
    List<Party> findByNamePatternWithDetails(@Param("namePattern") String namePattern)

    @Query("SELECT p FROM Party p WHERE LOWER(p.name) LIKE LOWER(CONCAT('%', :query, '%')) ESCAPE '\\' ORDER BY p.dateCreated DESC")
    List<Party> searchByQuery(@Param("query") String query)

    /**
     * Find party by GSTIN (case-insensitive). Used for B2B invoice matching.
     * Returns at most one party per GSTIN (unique constraint).
     */
    @Query("SELECT p FROM Party p WHERE UPPER(p.gstNumber) = UPPER(:gstin)")
    Optional<Party> findByGstNumber(@Param("gstin") String gstin)
}
