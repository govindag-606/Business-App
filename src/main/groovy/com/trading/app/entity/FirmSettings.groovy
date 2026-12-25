package com.trading.app.entity

import com.trading.app.entity.account.Account
import jakarta.persistence.*
import jakarta.validation.constraints.*
import org.hibernate.annotations.TenantId
import org.springframework.format.annotation.DateTimeFormat
import java.time.LocalDate

// One row per firm-user (tenant-scoped). Stores firm-level identity info;
// opening cash lives in Account entity.
@Entity
@Table(name = "firm_settings",
       uniqueConstraints = @UniqueConstraint(columnNames = "owner_user_id", name = "uk_firm_settings_owner"))
class FirmSettings {

    @TenantId
    @Column(name = "owner_user_id")
    Long ownerUserId


    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    Long id

    String firmName  = "My Trading Firm"
    String ownerName = "Owner"

    // Start of the current FY when saved; informational only (FY is fixed 1 April – 31 March).
    LocalDate financialYearStart = com.trading.app.util.FinancialYears.startOf(LocalDate.now())

    // ── Backup schedule (NONE = disabled). The scheduler runs hourly and triggers a backup
    //    whenever (now - lastAutoBackupAt) exceeds the chosen frequency's interval.
    @Enumerated(EnumType.STRING)
    BackupFrequency backupFrequency = BackupFrequency.NONE

    // How many auto-backup files to keep before pruning oldest. 0 = keep all.
    Integer backupRetentionCount = 7

    // Directory to write backups into. Created if missing. Default: ./backups
    String backupDirectory = "./backups"

    @Column(length = 15)
    String gstNumber                       // Optional: firm's GSTIN (15 chars) shown on invoices; null if not GST-registered

    // ── Invoice identity (all optional; shown on invoice only when filled) ──
    @Column(length = 500)
    String address                         // Street/market address, printed under firm name

    String state                           // e.g. UTTAR PRADESH — used for Place of Supply

    @Column(length = 2)
    String stateCode                       // GST state code, e.g. 09 — prefix of Place of Supply

    @Column(length = 20)
    String phone

    String email

    @Column(length = 14)
    String fssaiNumber                     // FSSAI license (food businesses)

    // ── Bank details block on invoice ──
    // Points to an Account (type=BANK). Details for the invoice footer are read
    // from that Account, so bookkeeping and invoice print share one source of truth.
    // Null = no bank block printed on invoices.
    @Column(name = "default_bank_account_id")
    Long defaultBankAccountId

    // ── Free-text notes / terms printed at invoice footer ──
    @Column(length = 1000)
    String invoiceNotes                    // e.g. "Empty containers will be of customer."
    @Column(length = 2000)
    String invoiceTerms                    // e.g. jurisdiction, complaint window

    // ── Financial reporting thresholds ──
    @NotNull(message = "Overdue threshold must be set")
    @Min(value = 1L, message = "Overdue threshold must be at least 1 day")
    @Max(value = 365L, message = "Overdue threshold cannot exceed 365 days")
    Integer overdueThresholdDays = 30      // Days past invoice date before payment is "overdue" (for aging reports)

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    Date lastAutoBackupAt

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    Date lastUpdated = new Date()

    /** Is this firm GST-registered? Determines which fields to show in UI. */
    @Transient
    boolean isRegistered() {
        return gstNumber != null && !gstNumber.trim().isEmpty()
    }
}
