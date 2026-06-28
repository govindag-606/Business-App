package com.trading.app.domain

import com.trading.app.entity.ReconciliationStatus
import java.time.LocalDateTime

/**
 * Value Object for reconciliation status.
 * Separates domain logic (status transitions) from presentation (badge colors).
 * Immutable, encapsulates status-related behavior.
 */
class ReconciliationStatusVO {

    final ReconciliationStatus status
    final LocalDateTime changedAt
    final String reason

    private ReconciliationStatusVO(ReconciliationStatus status, LocalDateTime changedAt, String reason) {
        this.status = status
        this.changedAt = changedAt
        this.reason = reason
    }

    static ReconciliationStatusVO pending() {
        new ReconciliationStatusVO(ReconciliationStatus.PENDING, LocalDateTime.now(), null)
    }

    static ReconciliationStatusVO matched(LocalDateTime at = LocalDateTime.now()) {
        new ReconciliationStatusVO(ReconciliationStatus.MATCHED, at, null)
    }

    static ReconciliationStatusVO unmatched(String reason, LocalDateTime at = LocalDateTime.now()) {
        new ReconciliationStatusVO(ReconciliationStatus.UNMATCHED, at, reason)
    }

    static ReconciliationStatusVO ambiguous(String reason, LocalDateTime at = LocalDateTime.now()) {
        new ReconciliationStatusVO(ReconciliationStatus.AMBIGUOUS, at, reason)
    }

    static ReconciliationStatusVO overridden(String reason, LocalDateTime at = LocalDateTime.now()) {
        new ReconciliationStatusVO(ReconciliationStatus.MANUAL_OVERRIDE, at, reason)
    }

    /**
     * Check if this status is in a terminal state (matched/unmatched/overridden).
     * @return true if status is terminal
     */
    boolean isTerminal() {
        status in [
            ReconciliationStatus.MATCHED,
            ReconciliationStatus.UNMATCHED,
            ReconciliationStatus.MANUAL_OVERRIDE
        ]
    }

    /**
     * Check if this status requires manual intervention.
     * @return true if pending or ambiguous
     */
    boolean requiresManualIntervention() {
        status in [
            ReconciliationStatus.PENDING,
            ReconciliationStatus.AMBIGUOUS
        ]
    }

    @Override
    String toString() {
        return "ReconciliationStatusVO{status=$status, changedAt=$changedAt, reason='$reason'}"
    }

    @Override
    boolean equals(Object o) {
        if (this.is(o)) return true
        if (!(o instanceof ReconciliationStatusVO)) return false
        ReconciliationStatusVO that = (ReconciliationStatusVO) o
        return status == that.status && reason == that.reason
    }

    @Override
    int hashCode() {
        return Objects.hash(status, reason)
    }
}
