package com.trading.app.repository

import com.trading.app.entity.SavedAddress
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Repository

@Repository
interface SavedAddressRepository extends JpaRepository<SavedAddress, Long> {
    List<SavedAddress> findAllByOrderByLabelAsc()
    boolean existsByAddress(String address)
}
