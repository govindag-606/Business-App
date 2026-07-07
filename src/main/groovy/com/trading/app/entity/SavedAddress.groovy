package com.trading.app.entity

import jakarta.persistence.*
import jakarta.validation.constraints.Size
import org.hibernate.annotations.TenantId

// Reusable address book entry (tenant-scoped). Free text, matching the
// free-text address model used by Party and FirmSettings.
@Entity
@Table(name = "saved_address")
class SavedAddress {

    @TenantId
    @Column(name = "owner_user_id")
    Long ownerUserId

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @Size(max = 100)
    @Column(nullable = false, length = 100)
    String label

    @Size(max = 600)
    @Column(nullable = false, length = 600)
    String address
}
