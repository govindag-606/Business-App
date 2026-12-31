package com.trading.app.repository

import com.trading.app.entity.UserCapability
import org.springframework.data.jpa.repository.JpaRepository

interface UserCapabilityRepository extends JpaRepository<UserCapability, Long> {
    List<UserCapability> findByUserId(Long userId)
    void deleteByUserIdAndCapability(Long userId, String capability)
    void deleteByUserId(Long userId)
    boolean existsByUserIdAndCapability(Long userId, String capability)
}
