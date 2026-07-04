package com.trading.app.entity

import com.trading.app.entity.ledger.Transaction
import com.trading.app.entity.party.Party
import jakarta.persistence.*
import org.hibernate.annotations.TenantId
import org.springframework.format.annotation.DateTimeFormat
import jakarta.validation.constraints.*
import java.time.LocalDateTime

@Entity
@Table(name = "document")
class Document {

    @TenantId
    @Column(name = "owner_user_id")
    Long ownerUserId


    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    @NotBlank(message = "File name cannot be blank")
    @Size(max = 255, message = "File name cannot exceed 255 characters")
    String fileName

    @NotBlank(message = "MIME type cannot be blank")
    String mimeType

    @NotNull(message = "File size cannot be null")
    Long fileSize

    @NotBlank(message = "Storage path cannot be blank")
    String storagePath

    @NotNull(message = "Upload date cannot be null")
    @Temporal(TemporalType.TIMESTAMP)
    Date uploadedAt = new Date()

    // Foreign keys (at least one should be set)
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "party_id")
    Party party

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "transaction_id")
    Transaction transaction

    @Size(max = 500, message = "Notes cannot exceed 500 characters")
    String notes
}
