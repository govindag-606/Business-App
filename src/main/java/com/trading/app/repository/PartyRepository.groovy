package com.trading.app.repository

import com.trading.app.entity.Party
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository

@Repository
interface PartyRepository extends JpaRepository<Party, Long> {
    List<Party> findByType(String type)
    List<Party> findByNameContainingIgnoreCase(String name)
}