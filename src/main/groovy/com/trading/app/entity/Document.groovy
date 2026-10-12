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

    // All attachments are optional. In practice, every upload today comes from the
    // transaction edit page and sets `transaction` only — `party` is reserved for
    // a future party-document feature; UI never populates it. Either or both may
    // be null.
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "party_id")
    Party party

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "transaction_id")
    Transaction transaction

    @Size(max = 500, message = "Notes cannot exceed 500 characters")
    String notes

    /**
     * PRIMARY_BILL: the uploaded invoice/bill (max 1 per transaction — enforced in DocumentService).
     * SUPPORTING: everything else (transport, e-way, clearance, etc.).
     */
    @NotNull(message = "Document kind must be set")
    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, length = 20)
    DocumentKind kind = DocumentKind.SUPPORTING

    /** Free-text label for supporting docs ("Transport", "E-way Bill", "Clearance"…). Null for primary bills. */
    @Size(max = 100, message = "Category cannot exceed 100 characters")
    @Column(name = "category", length = 100)
    String category
}
