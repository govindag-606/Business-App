package com.trading.app.service

import com.trading.app.repository.*
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class UserService {

    private final UserRepository userRepository
    private final EntityManager entityManager

    UserService(UserRepository userRepository, EntityManager entityManager) {
        this.userRepository = userRepository
        this.entityManager = entityManager
    }

    @Transactional
    void deleteUserAndFirmData(Long userId) {
        def user = userRepository.findById(userId).orElse(null)
        if (user == null) return

        if (user.role == "ADMIN") {
            throw new IllegalArgumentException("Cannot delete admin users")
        }

        // Delete all firm data by ownerUserId (tables in reverse FK dependency order)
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

        // Delete the user
        userRepository.delete(user)
    }
}
