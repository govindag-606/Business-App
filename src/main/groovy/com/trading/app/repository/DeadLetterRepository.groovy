package com.trading.app.repository

import com.trading.app.entity.DeadLetter
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.stereotype.Repository

@Repository
interface DeadLetterRepository extends JpaRepository<DeadLetter, Long> {

    /**
     * Find all pending dead letters for a tenant.
     */
    @Query("SELECT dl FROM DeadLetter dl WHERE dl.status = 'PENDING' AND dl.ownerUserId = :ownerUserId ORDER BY dl.failureTime DESC")
    List<DeadLetter> findPendingByTenant(@Param("ownerUserId") Long ownerUserId)

    /**
     * Find all dead letters by event type.
     */
    @Query("SELECT dl FROM DeadLetter dl WHERE dl.eventType = :eventType ORDER BY dl.failureTime DESC")
    List<DeadLetter> findByEventType(@Param("eventType") String eventType)

    /**
     * Find all dead letters by listener name.
     */
    @Query("SELECT dl FROM DeadLetter dl WHERE dl.listenerName = :listenerName ORDER BY dl.failureTime DESC")
    List<DeadLetter> findByListenerName(@Param("listenerName") String listenerName)

    /**
     * Count pending dead letters for a tenant.
     */
    @Query("SELECT COUNT(dl) FROM DeadLetter dl WHERE dl.status = 'PENDING' AND dl.ownerUserId = :ownerUserId")
    Long countPending(@Param("ownerUserId") Long ownerUserId)
}
