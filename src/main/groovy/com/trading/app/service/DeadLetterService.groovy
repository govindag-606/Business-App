package com.trading.app.service

import com.trading.app.entity.DeadLetter
import com.trading.app.repository.DeadLetterRepository
import com.trading.app.security.TenantContext
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.ApplicationEvent
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime

/**
 * Dead Letter Service: Captures failed event listener invocations.
 *
 * When an event listener fails (e.g., BalanceUpdateListener throws exception),
 * the event is queued here for manual inspection and retry.
 *
 * Prevents listener failures from being silently ignored.
 */
@Component
class DeadLetterService {
    private static final Logger log = LoggerFactory.getLogger(DeadLetterService)

    @Autowired DeadLetterRepository deadLetterRepository

    @Transactional
    void queue(ApplicationEvent event, String listenerName, Exception error) {
        try {
            def deadLetter = new DeadLetter(
                eventType: event.class.simpleName,
                listenerName: listenerName,
                eventPayload: event.toString(),  // Simplified; could serialize to JSON
                errorMessage: error.message,
                errorStackTrace: getStackTraceAsString(error),
                failureTime: LocalDateTime.now(),
                retryCount: 0,
                status: "PENDING",
                ownerUserId: TenantContext.getUserId() ?: -1L  // ADMIN sentinel if no tenant
            )

            deadLetterRepository.save(deadLetter)
            log.warn("Event queued to dead letter: id={}, event={}, listener={}, reason={}",
                deadLetter.id, event.class.simpleName, listenerName, error.message)
        } catch (Exception e) {
            // Dead letter queueing itself failed; log and give up
            log.error("Failed to queue dead letter: event={}, listener={}, error={}",
                event.class.simpleName, listenerName, e.message, e)
        }
    }

    @Transactional
    void retryDeadLetter(Long deadLetterId) {
        def deadLetter = deadLetterRepository.findById(deadLetterId)
            .orElseThrow { new IllegalArgumentException("Dead letter not found: $deadLetterId") }

        deadLetter.retryCount += 1
        deadLetter.lastRetryTime = LocalDateTime.now()

        // In production: Re-invoke the actual listener here
        // For now: Mark as "NEEDS_MANUAL_INTERVENTION"
        deadLetter.status = "RETRIED"

        deadLetterRepository.save(deadLetter)
        log.info("Dead letter retry attempted: id={}, retryCount={}", deadLetterId, deadLetter.retryCount)
    }

    @Transactional
    void markAsResolved(Long deadLetterId) {
        def deadLetter = deadLetterRepository.findById(deadLetterId)
            .orElseThrow { new IllegalArgumentException("Dead letter not found: $deadLetterId") }

        deadLetter.status = "RESOLVED"
        deadLetter.resolvedTime = LocalDateTime.now()

        deadLetterRepository.save(deadLetter)
        log.info("Dead letter marked resolved: id={}", deadLetterId)
    }

    private String getStackTraceAsString(Exception e) {
        def writer = new StringWriter()
        e.printStackTrace(new PrintWriter(writer))
        writer.toString().take(2000)  // Limit to 2000 chars
    }
}
