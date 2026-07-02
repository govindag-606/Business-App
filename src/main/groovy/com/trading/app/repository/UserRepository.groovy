package com.trading.app.repository

import com.trading.app.entity.User
import org.springframework.data.jpa.repository.JpaRepository

interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByUsername(String username)
    boolean existsByUsername(String username)
    List<User> findAllByOrderByUsernameAsc()
}
