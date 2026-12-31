package com.trading.app.entity

import groovy.transform.ToString
import jakarta.persistence.*
import jakarta.persistence.Version
import jakarta.validation.constraints.*
import org.hibernate.annotations.Where
import org.springframework.format.annotation.DateTimeFormat

// "user" is reserved in most SQL dialects, hence table name app_user.
// User is NOT tenant-scoped — it IS the tenant identity. No @TenantId here.
// Soft-delete: @Where filters deleted_at IS NULL from queries.
// Unique constraint on username applies only to active users (enforced via query validation).
// Database recommendations (for production):
//   CREATE INDEX idx_app_user_deleted_at ON app_user(deleted_at)  -- for soft-delete filtering
//   CREATE INDEX idx_app_user_username_active ON app_user(username) WHERE deleted_at IS NULL  -- partial index
@Entity
@ToString(includeNames = true, excludes = "passwordHash")
@Where(clause = "deleted_at IS NULL")
@Table(name = "app_user",
       uniqueConstraints = @UniqueConstraint(columnNames = "username", name = "uk_app_user_username"))
class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @NotBlank(message = "Username cannot be blank")
    @Size(min = 3, max = 64, message = "Username must be between 3 and 64 characters")
    @Pattern(regexp = '^[a-zA-Z0-9_.-]+$',
             message = 'Username may only contain letters, digits, and _ . -')
    String username

    @NotBlank
    @Column(nullable = false, length = 100)
    String passwordHash

    @NotBlank(message = "Role cannot be blank")
    @Size(max = 16)
    String role                  // see Roles: ADMIN (super) | FIRM_ADMIN | FIRM_EDITOR | FIRM_VIEWER

    @Size(max = 200, message = "Firm name cannot exceed 200 characters")
    String firmName              // display name for FIRM_ADMIN (owner); null otherwise

    // null for ADMIN (super) and FIRM_ADMIN (firm owner); for sub-users = owner's user id.
    // Tenancy resolver uses this to scope sub-user sessions to the firm owner's data.
    @Column(name = "parent_firm_user_id")
    Long parentFirmUserId

    Boolean active = true

    // Set to true when the user is seeded with a generated/one-time password; cleared on the
    // first successful change-password. The MustChangePasswordInterceptor redirects every
    // request to the change-password form while this is true.
    @Column(name = "must_change_password", nullable = false)
    Boolean mustChangePassword = false

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    Date deletedAt               // soft-delete; null = active

    @Version Long version = 0L
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    Date dateCreated = new Date()
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    Date lastUpdated = new Date()

    @PrePersist
    void onPersist() {
        this.dateCreated = this.dateCreated ?: new Date()
        this.lastUpdated = new Date()
    }

    @PreUpdate
    void onUpdate() {
        this.lastUpdated = new Date()
    }
}
