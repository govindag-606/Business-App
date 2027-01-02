package com.trading.app.repository

import com.trading.app.entity.User
import org.springframework.data.jpa.repository.JpaRepository

interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByUsername(String username)

    /** Empty as well when the login or its firm is switched off or deleted. */
    @org.springframework.data.jpa.repository.Query("""SELECT u FROM User u WHERE u.username = ?1 AND u.active = true AND u.deletedAt IS NULL
        AND (u.firmId IS NULL OR EXISTS (SELECT f.id FROM Firm f WHERE f.id = u.firmId AND f.deletedAt IS NULL))""")
    Optional<User> findAllowedToSignIn(String username)

    boolean existsByUsername(String username)
    List<User> findAllByOrderByUsernameAsc()

    // All users under a given firm, any role (for FirmUserController listing).
    List<User> findByFirmIdOrderByUsernameAsc(Long firmId)

    // All users with a given role under a firm (e.g. count active FIRM_ADMINs).
    List<User> findByFirmIdAndRoleOrderByUsernameAsc(Long firmId, String role)

    // Count active users with a given role under a firm — for last-admin guards.
    long countByRoleAndFirmIdAndActiveTrue(String role, Long firmId)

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
