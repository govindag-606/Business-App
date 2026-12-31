package com.trading.app.entity

import groovy.transform.ToString
import jakarta.persistence.*
import jakarta.persistence.Version
import jakarta.validation.constraints.*
import org.hibernate.annotations.Where
import org.springframework.format.annotation.DateTimeFormat

// First-class firm (tenant) row. Every tenant table filters by firm_id; every user that
// belongs to a firm (FIRM_ADMIN / FIRM_EDITOR / FIRM_VIEWER) carries firm_id → this row.
// Soft-delete: a deleted firm vanishes from every @Where-filtered query.
@Entity
@ToString(includeNames = true)
@Where(clause = "deleted_at IS NULL")
@Table(name = "firm")
class Firm {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @NotBlank(message = "Firm name cannot be blank")
    @Size(min = 2, max = 200, message = "Firm name must be between 2 and 200 characters")
    @Column(nullable = false, length = 200)
    String name

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    Date deletedAt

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
