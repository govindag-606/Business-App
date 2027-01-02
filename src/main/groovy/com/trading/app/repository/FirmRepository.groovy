package com.trading.app.repository

import com.trading.app.entity.Firm
import jakarta.persistence.LockModeType
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Lock
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.transaction.annotation.Transactional

interface FirmRepository extends JpaRepository<Firm, Long> {

    // deleted_at is set for a switched-off firm and for a deleted one. Deleting also deletes every login of the firm,
    // switching off none, so the logins tell them apart. Native, because @Where hides both.
    @Query(value = "SELECT f.* FROM firm f WHERE f.deleted_at IS NULL OR EXISTS (SELECT 1 FROM app_user u WHERE u.firm_id = f.id AND u.deleted_at IS NULL) ORDER BY f.name", nativeQuery = true)
    List<Firm> findAllNotDeleted()

    // @Where on Firm filters deleted_at IS NULL in JPQL, but findById on an entity id
    // skips @Where unless we override it.
    @Query("SELECT f FROM Firm f WHERE f.id = ?1 AND f.deletedAt IS NULL")
    Optional<Firm> findById(Long id)

    /** Waits for the other saves of this firm that hold it. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT f FROM Firm f WHERE f.id = ?1")
    Optional<Firm> findByIdForUpdate(Long id)

    // An update, because save() does not find a row that @Where hides and would insert a second firm.
    @Modifying
    @Transactional
    @Query(value = "UPDATE firm f SET deleted_at = NULL, last_updated = CURRENT_TIMESTAMP, version = version + 1 WHERE f.id = ?1 AND EXISTS (SELECT 1 FROM app_user u WHERE u.firm_id = f.id AND u.deleted_at IS NULL)", nativeQuery = true)
    int switchOn(Long id)
}
