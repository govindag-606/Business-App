package com.trading.app.entity

import jakarta.persistence.*
import java.time.LocalDateTime

@Entity
@Table(name = "dead_letter")
class DeadLetter {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @Column(name = "event_type", nullable = false)
    String eventType  // e.g., "TransactionCreatedEvent"

    @Column(name = "listener_name", nullable = false)
    String listenerName  // e.g., "BalanceUpdateListener"

    @Column(name = "event_payload", columnDefinition = "TEXT")
    String eventPayload  // Serialized event details

    @Column(name = "error_message", columnDefinition = "TEXT")
    String errorMessage  // Exception message

    @Column(name = "error_stack_trace", columnDefinition = "TEXT")
    String errorStackTrace  // Full stack trace

    @Column(name = "failure_time", nullable = false)
    LocalDateTime failureTime

    @Column(name = "last_retry_time")
    LocalDateTime lastRetryTime

    @Column(name = "resolved_time")
    LocalDateTime resolvedTime

    @Column(name = "retry_count", nullable = false)
    Integer retryCount = 0

    @Column(name = "status", nullable = false)
    String status  // PENDING, RETRIED, RESOLVED, MANUAL_INTERVENTION

    @Column(name = "owner_user_id", nullable = false)
    Long ownerUserId  // Tenant ID or -1 for ADMIN

    @Column(name = "date_created", nullable = false)
    LocalDateTime dateCreated = LocalDateTime.now()

    @Override
    String toString() {
        return "DeadLetter[id=$id, event=$eventType, listener=$listenerName, status=$status]"
    }
}
