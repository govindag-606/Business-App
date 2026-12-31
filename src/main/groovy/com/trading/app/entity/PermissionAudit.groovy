package com.trading.app.entity

import jakarta.persistence.*
import jakarta.validation.constraints.*
import org.springframework.format.annotation.DateTimeFormat

// Append-only audit of role, capability and active-flag changes on app_user rows.
// Not @TenantId-scoped at the Hibernate level because super ADMIN also writes here
// (change_type ROLE_CHANGE when creating or demoting a firm owner); owner_user_id is
// present for per-firm querying.
@Entity
@Table(name = "permission_audit")
class PermissionAudit {

    static final String TYPE_ROLE_CHANGE       = "ROLE_CHANGE"
    static final String TYPE_CAPABILITY_GRANT  = "CAPABILITY_GRANT"
    static final String TYPE_CAPABILITY_REVOKE = "CAPABILITY_REVOKE"
    static final String TYPE_ACTIVE_CHANGE     = "ACTIVE_CHANGE"
    static final String TYPE_PASSWORD_RESET    = "PASSWORD_RESET"
    static final String TYPE_USER_DELETE       = "USER_DELETE"

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @NotNull
    @Column(name = "owner_user_id", nullable = false)
    Long ownerUserId

    @NotNull
    @Column(name = "target_user_id", nullable = false)
    Long targetUserId

    @NotNull
    @Column(name = "changed_by_user_id", nullable = false)
    Long changedByUserId

    @NotBlank
    @Size(max = 32)
    @Column(name = "change_type", nullable = false, length = 32)
    String changeType

    @Size(max = 255)
    @Column(name = "old_value")
    String oldValue

    @Size(max = 255)
    @Column(name = "new_value")
    String newValue

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    @Column(name = "changed_at", nullable = false)
    Date changedAt = new Date()

    @PrePersist
    void onPersist() {
        this.changedAt = this.changedAt ?: new Date()
    }
}
