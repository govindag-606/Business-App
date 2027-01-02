package com.trading.app.repository

import com.trading.app.entity.UserCapability
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query

interface UserCapabilityRepository extends JpaRepository<UserCapability, Long> {
    List<UserCapability> findByUserId(Long userId)

    /** Native, so the tenant filter does not apply: rights are read at login, before the firm is known. */
    @Query(value = "SELECT capability FROM user_capability WHERE user_id = ?1", nativeQuery = true)
    List<String> findCapabilitiesOf(Long userId)

    void deleteByUserIdAndCapability(Long userId, String capability)
    void deleteByUserId(Long userId)
    boolean existsByUserIdAndCapability(Long userId, String capability)
}
