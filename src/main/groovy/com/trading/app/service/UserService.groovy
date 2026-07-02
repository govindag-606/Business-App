package com.trading.app.service

import com.trading.app.event.UserDeletedEvent
import com.trading.app.repository.*
import jakarta.persistence.EntityManager
import org.springframework.context.ApplicationEventPublisher
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.slf4j.Logger
import org.slf4j.LoggerFactory

@Service
class UserService {

    private static final Logger log = LoggerFactory.getLogger(UserService.class)

    private final UserRepository userRepository
    private final EntityManager entityManager
    private final ApplicationEventPublisher eventPublisher

    UserService(UserRepository userRepository,
                EntityManager entityManager,
                ApplicationEventPublisher eventPublisher) {
        this.userRepository = userRepository
        this.entityManager = entityManager
        this.eventPublisher = eventPublisher
    }

    // Helper for @PreAuthorize("... or @userService.isCurrentUser(#id)")
    boolean isCurrentUser(Long userId) {
        def auth = SecurityContextHolder.getContext().getAuthentication()
        if (auth == null || !auth.isAuthenticated()) return false
        def currentUser = userRepository.findByUsername(auth.getName()).orElse(null)
        return currentUser?.id == userId
    }

    @Transactional
    void deleteUserAndFirmData(Long userId, Long deletedByUserId) {
        long startTime = System.currentTimeMillis()
        def user = userRepository.findById(userId).orElse(null)
        if (user == null) {
            throw new IllegalArgumentException("User not found: $userId")
        }

        if (user.role == "ADMIN") {
            throw new IllegalArgumentException("Cannot delete admin users")
        }

        // Soft-delete: mark user as deleted
        user.deletedAt = new Date()
        userRepository.save(user)
        log.debug("Soft-deleted user {} in {}ms", userId, System.currentTimeMillis() - startTime)

        // Hard-delete firm data (no recovery needed for tenant data)
        // Delete in reverse FK dependency order to avoid constraint violations.
        // FK dependencies (child → parent):
        //   TRANSACTION_RECONCILIATION → TRANSACTION, PAYMENT_HISTORY
        //   DOCUMENT → PARTY, TRANSACTION
        //   PAYMENT_HISTORY → TRANSACTION, ACCOUNT
        //   ADVANCE_REFUND → PARTY, CASH_PAYMENT
        //   EXPENSE → ACCOUNT
        //   CASH_PAYMENT → PARTY, ACCOUNT
        //   TRANSACTION → PARTY, PRODUCT
        //   INVENTORY → PRODUCT
        //   (ACCOUNT, PRODUCT, PARTY, FIRM_SETTINGS have no FK dependencies)
        // If new FKs added, update delete order below.
        long firmDataStart = System.currentTimeMillis()
        log.info("Cascading delete of firm data for user {} (username: {})", userId, user.username)

        def tables = [
            'TRANSACTION_RECONCILIATION', 'DOCUMENT', 'PAYMENT_HISTORY', 'ADVANCE_REFUND',
            'EXPENSE', 'CASH_PAYMENT', 'TRANSACTION', 'INVENTORY', 'ACCOUNT',
            'PRODUCT', 'PARTY', 'FIRM_SETTINGS'
        ]

        tables.each { table ->
            long tableStart = System.currentTimeMillis()
            int rowsDeleted = entityManager.createNativeQuery(
                "DELETE FROM \"PUBLIC\".\"${table}\" WHERE OWNER_USER_ID = ?1")
                .setParameter(1, userId).executeUpdate()
            long tableDuration = System.currentTimeMillis() - tableStart
            if (rowsDeleted > 0) {
                log.debug("Deleted {} rows from {} in {}ms", rowsDeleted, table, tableDuration)
            }
        }

        long firmDataDuration = System.currentTimeMillis() - firmDataStart
        log.info("Firm data deletion complete in {}ms", firmDataDuration)

        // Publish event for listeners (audit, notifications, etc.)
        eventPublisher.publishEvent(new UserDeletedEvent(this, user, deletedByUserId))

        long totalDuration = System.currentTimeMillis() - startTime
        log.info("User {} completely deleted by {} in {}ms", userId, deletedByUserId, totalDuration)
    }
}
