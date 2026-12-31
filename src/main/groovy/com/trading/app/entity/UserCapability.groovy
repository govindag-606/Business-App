package com.trading.app.entity

import jakarta.persistence.*
import jakarta.validation.constraints.*
import org.hibernate.annotations.TenantId
import org.springframework.format.annotation.DateTimeFormat

// One row per (user, capability) grant. Uniqueness is enforced at the DB level
// by uk_user_capability (user_id, capability). FIRM_ADMIN rows do not exist here
// — they are implicit and handled at authority-build time.
@Entity
@Table(name = "user_capability")
class UserCapability {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @NotNull
    @Column(name = "user_id", nullable = false)
    Long userId

    @NotBlank
    @Size(max = 64)
    @Column(nullable = false, length = 64)
    String capability

    @TenantId
    @Column(name = "owner_user_id", nullable = false)
    Long ownerUserId

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    @Column(name = "date_created", nullable = false)
    Date dateCreated = new Date()

    @PrePersist
    void onPersist() {
        this.dateCreated = this.dateCreated ?: new Date()
    }
}
