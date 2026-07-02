package com.trading.app.service

import com.trading.app.event.UserDeletedEvent
import com.trading.app.repository.*
import jakarta.persistence.EntityManager
import org.springframework.context.ApplicationEventPublisher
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

    @Transactional
    void deleteUserAndFirmData(Long userId, Long deletedByUserId) {
        def user = userRepository.findById(userId).orElse(null)
        if (user == null) {
            throw new IllegalArgumentException("User not found")
        }

        if (user.role == "ADMIN") {
            throw new IllegalArgumentException("Cannot delete admin users")
        }

        // Soft-delete: mark user as deleted
        user.deletedAt = new Date()
        userRepository.save(user)

        // Hard-delete firm data (no recovery needed for tenant data)
        log.info("Deleting all firm data for user {}", userId)
        entityManager.createNativeQuery(
            "DELETE FROM TRANSACTION_RECONCILIATION WHERE OWNER_USER_ID = ?1").setParameter(1, userId).executeUpdate()
        entityManager.createNativeQuery(
            "DELETE FROM DOCUMENT WHERE OWNER_USER_ID = ?1").setParameter(1, userId).executeUpdate()
        entityManager.createNativeQuery(
            "DELETE FROM PAYMENT_HISTORY WHERE OWNER_USER_ID = ?1").setParameter(1, userId).executeUpdate()
        entityManager.createNativeQuery(
            "DELETE FROM ADVANCE_REFUND WHERE OWNER_USER_ID = ?1").setParameter(1, userId).executeUpdate()
        entityManager.createNativeQuery(
            "DELETE FROM EXPENSE WHERE OWNER_USER_ID = ?1").setParameter(1, userId).executeUpdate()
        entityManager.createNativeQuery(
            "DELETE FROM CASH_PAYMENT WHERE OWNER_USER_ID = ?1").setParameter(1, userId).executeUpdate()
        entityManager.createNativeQuery(
            "DELETE FROM TRANSACTION WHERE OWNER_USER_ID = ?1").setParameter(1, userId).executeUpdate()
        entityManager.createNativeQuery(
            "DELETE FROM INVENTORY WHERE OWNER_USER_ID = ?1").setParameter(1, userId).executeUpdate()
        entityManager.createNativeQuery(
            "DELETE FROM ACCOUNT WHERE OWNER_USER_ID = ?1").setParameter(1, userId).executeUpdate()
        entityManager.createNativeQuery(
            "DELETE FROM PRODUCT WHERE OWNER_USER_ID = ?1").setParameter(1, userId).executeUpdate()
        entityManager.createNativeQuery(
            "DELETE FROM PARTY WHERE OWNER_USER_ID = ?1").setParameter(1, userId).executeUpdate()
        entityManager.createNativeQuery(
            "DELETE FROM FIRM_SETTINGS WHERE OWNER_USER_ID = ?1").setParameter(1, userId).executeUpdate()

        // Publish event for listeners (audit, notifications, etc.)
        eventPublisher.publishEvent(new UserDeletedEvent(this, user, deletedByUserId))
        log.info("User {} deleted by {}", userId, deletedByUserId)
    }
}
