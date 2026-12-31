package com.trading.app.repository

import com.trading.app.entity.User
import org.springframework.data.jpa.repository.JpaRepository

interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByUsername(String username)
    boolean existsByUsername(String username)
    List<User> findAllByOrderByUsernameAsc()

    // Sub-users of a given firm owner (for FirmUserController listing).
    List<User> findByParentFirmUserIdOrderByUsernameAsc(Long parentFirmUserId)

    // Firm owners (role = FIRM_ADMIN AND parent_firm_user_id IS NULL).
    @org.springframework.data.jpa.repository.Query(
        "SELECT u FROM User u WHERE u.role = 'FIRM_ADMIN' AND u.parentFirmUserId IS NULL AND u.deletedAt IS NULL")
    List<User> findFirmOwners()

    // Count active users with a given role under a firm — for last-admin guards.
    long countByRoleAndParentFirmUserIdAndActiveTrue(String role, Long parentFirmUserId)

    // Count active super ADMINs — for last-super-admin guard.
    long countByRoleAndActiveTrue(String role)

    // Override findById to respect soft-delete (@Where not applied by default on findById)
    @org.springframework.data.jpa.repository.Query("SELECT u FROM User u WHERE u.id = ?1 AND u.deletedAt IS NULL")
    Optional<User> findById(Long id)

    // Find users including soft-deleted (for duplicate checking).
    // MUST be nativeQuery — @Where(deleted_at IS NULL) on User is applied to JPQL too,
    // silently filtering out the soft-deleted rows this method is meant to find.
    @org.springframework.data.jpa.repository.Query(
        value = "SELECT * FROM app_user WHERE username = ?1",
        nativeQuery = true)
    Optional<User> findByUsernameIncludingDeleted(String username)
}
