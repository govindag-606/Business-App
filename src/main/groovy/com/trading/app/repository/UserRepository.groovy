package com.trading.app.repository

import com.trading.app.entity.User
import org.springframework.data.jpa.repository.JpaRepository

interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByUsername(String username)
    boolean existsByUsername(String username)
    List<User> findAllByOrderByUsernameAsc()

    // Override findById to respect soft-delete (@Where not applied by default on findById)
    @org.springframework.data.jpa.repository.Query("SELECT u FROM User u WHERE u.id = ?1 AND u.deletedAt IS NULL")
    Optional<User> findById(Long id)

    // Find users including soft-deleted (for duplicate checking)
    @org.springframework.data.jpa.repository.Query("SELECT u FROM User u WHERE u.username = ?1")
    Optional<User> findByUsernameIncludingDeleted(String username)
}
