package com.trading.app.service
import groovy.transform.PackageScope

import com.trading.app.repository.*
import jakarta.persistence.EntityManager
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.slf4j.Logger
import org.slf4j.LoggerFactory

@Service
class UserService {

    private static final Logger log = LoggerFactory.getLogger(UserService.class)

    @PackageScope final UserRepository userRepository
    @PackageScope final FirmRepository firmRepository
    @PackageScope final EntityManager entityManager

    UserService(UserRepository userRepository,
                FirmRepository firmRepository,
                EntityManager entityManager) {
        this.userRepository = userRepository
        this.firmRepository = firmRepository
        this.entityManager = entityManager
    }

    // Helper for @PreAuthorize("... or @userService.isCurrentUser(#id)")
    boolean isCurrentUser(Long userId) {
        def auth = SecurityContextHolder.getContext().getAuthentication()
        if (auth == null || !auth.isAuthenticated()) return false
        def currentUser = userRepository.findByUsername(auth.getName()).orElse(null)
        return currentUser?.id == userId
    }

    @Transactional
    void updatePassword(Long userId, String encodedPassword) {
        def user = userRepository.findById(userId)
            .orElseThrow { new IllegalArgumentException("User not found: $userId") }
        user.passwordHash = encodedPassword
        user.mustChangePassword = false
        userRepository.save(user)
    }

    // Soft-delete every user of a firm and hard-delete every tenant row keyed to firm_id.
    // Then soft-delete the firm itself. firm_id FKs on tenant tables keep the delete clean.
    @Transactional
    void deleteFirmAndAllData(Long firmId, Long deletedByUserId) {
        long startTime = System.currentTimeMillis()
        def firm = firmRepository.findById(firmId).orElse(null)
        if (firm == null) {
            throw new IllegalArgumentException("Firm not found: $firmId")
        }

        // 1) Soft-delete every user attached to this firm (rename usernames so slots are reusable).
        def users = userRepository.findByFirmIdOrderByUsernameAsc(firmId)
        users.each { u ->
            u.deletedAt = new Date()
            String original = u.username
            u.username = "_del_${u.id}_${original}".take(64)
            userRepository.save(u)
            entityManager.createNativeQuery("DELETE FROM user_capability WHERE user_id = ?1")
                .setParameter(1, u.id).executeUpdate()
        }
        if (users) log.info("Soft-deleted {} user(s) of firm {}", users.size(), firmId)

        // 2) Hard-delete tenant rows for this firm — children first.
        long firmDataStart = System.currentTimeMillis()
        log.info("Cascading delete of firm data for firm {} (name: {})", firmId, firm.name)

        def tables = DataPortabilityService.tenantTablesChildrenFirst()
        tables.each { table ->
            long tableStart = System.currentTimeMillis()
            int rowsDeleted = entityManager.createNativeQuery(
                "DELETE FROM \"PUBLIC\".\"${table}\" WHERE FIRM_ID = ?1")
                .setParameter(1, firmId).executeUpdate()
            long tableDuration = System.currentTimeMillis() - tableStart
            if (rowsDeleted > 0) {
                log.debug("Deleted {} rows from {} in {}ms", rowsDeleted, table, tableDuration)
            }
        }

        // 3) Soft-delete the firm row itself.
        firm.deletedAt = new Date()
        firmRepository.save(firm)

        long firmDataDuration = System.currentTimeMillis() - firmDataStart
        log.info("Firm data deletion complete in {}ms", firmDataDuration)

        long totalDuration = System.currentTimeMillis() - startTime
        log.info("Firm {} completely deleted by user {} in {}ms", firmId, deletedByUserId, totalDuration)
    }
}
