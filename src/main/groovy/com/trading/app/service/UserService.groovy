package com.trading.app.service
import groovy.transform.PackageScope

import com.trading.app.repository.*
import jakarta.persistence.EntityManager
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.slf4j.Logger
import org.slf4j.LoggerFactory

@Service
class UserService {

    private static final Logger log = LoggerFactory.getLogger(UserService.class)

    @PackageScope final UserRepository userRepository
    @PackageScope final EntityManager entityManager

    UserService(UserRepository userRepository,
                EntityManager entityManager) {
        this.userRepository = userRepository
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

    @Transactional
    void deleteUserAndFirmData(Long userId, Long deletedByUserId) {
        long startTime = System.currentTimeMillis()
        def user = userRepository.findById(userId).orElse(null)
        if (user == null) {
            throw new IllegalArgumentException("User not found: $userId")
        }

        if (user.role == com.trading.app.security.Roles.ADMIN) {
            throw new IllegalArgumentException("Cannot delete admin users")
        }

        // Soft-delete every sub-user that belongs to this firm first; the FK on
        // user_capability.user_id then lets us clear their capability grants cleanly.
        def subUsers = userRepository.findByParentFirmUserIdOrderByUsernameAsc(userId)
        subUsers.each { su ->
            su.deletedAt = new Date()
            String origSu = su.username
            su.username = "_del_${su.id}_${origSu}".take(64)
            userRepository.save(su)
            entityManager.createNativeQuery("DELETE FROM user_capability WHERE user_id = ?1")
                .setParameter(1, su.id).executeUpdate()
        }
        if (subUsers) log.info("Soft-deleted {} sub-user(s) of firm {}", subUsers.size(), userId)

        // Soft-delete the firm owner. Rename the username so the slot is reusable
        // (the UNIQUE constraint on username applies to all rows, not just active ones).
        // Prefix with `_del_{id}_` so the original name is still recoverable from the archive.
        user.deletedAt = new Date()
        String originalName = user.username
        user.username = "_del_${userId}_${originalName}".take(64)  // honor the @Size(max=64)
        userRepository.save(user)
        log.debug("Soft-deleted user {} (renamed from '{}' to '{}') in {}ms",
                  userId, originalName, user.username, System.currentTimeMillis() - startTime)

        // Hard-delete firm data (no recovery needed for tenant data)
        // Children first (no FK violations); the list is shared with firm backup/restore.
        long firmDataStart = System.currentTimeMillis()
        log.info("Cascading delete of firm data for user {} (username: {})", userId, user.username)

        def tables = DataPortabilityService.tenantTablesChildrenFirst()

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

        long totalDuration = System.currentTimeMillis() - startTime
        log.info("User {} completely deleted by {} in {}ms", userId, deletedByUserId, totalDuration)
    }
}
