package com.trading.app.entity

import groovy.transform.ToString
import org.hibernate.annotations.TenantId
import org.springframework.format.annotation.DateTimeFormat
import jakarta.persistence.*
import java.time.LocalDate


@Entity
@ToString(includeNames = true)
@Table(name = "inventory",
       uniqueConstraints = @UniqueConstraint(columnNames = ["firm_id", "product_id"],
                                             name = "uk_inventory_tenant_product"))
class Inventory {

    @TenantId
    @Column(name = "firm_id")
    Long firmId

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @Version
    Long version = 0L

    @ManyToOne(fetch = FetchType.EAGER)  // Changed to EAGER for easier loading
    @JoinColumn(name = "product_id")
    Product product

    BigDecimal quantity = 0.0
    BigDecimal averagePrice = 0.0      // stockValue / quantity, rounded for display
    BigDecimal stockValue = 0.0        // what this stock is worth in the Inventory ledger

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
