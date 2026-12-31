package com.trading.app.repository

import com.trading.app.entity.Firm
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query

interface FirmRepository extends JpaRepository<Firm, Long> {

    List<Firm> findAllByOrderByNameAsc()

    // @Where on Firm filters deleted_at IS NULL in JPQL, but findById on an entity id
    // skips @Where unless we override it.
    @Query("SELECT f FROM Firm f WHERE f.id = ?1 AND f.deletedAt IS NULL")
    Optional<Firm> findById(Long id)

    @Query(value = "SELECT * FROM firm WHERE id = ?1", nativeQuery = true)
    Optional<Firm> findByIdIncludingDeleted(Long id)
}
