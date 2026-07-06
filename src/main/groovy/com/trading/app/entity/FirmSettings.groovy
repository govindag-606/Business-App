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

    // Financial year start — used by reports to default date ranges
    LocalDate financialYearStart = LocalDate.now().withMonth(4).withDayOfMonth(1)

    // ── Backup schedule (NONE = disabled). The scheduler runs hourly and triggers a backup
    //    whenever (now - lastAutoBackupAt) exceeds the chosen frequency's interval.
    @Enumerated(EnumType.STRING)
    BackupFrequency backupFrequency = BackupFrequency.NONE

    // How many auto-backup files to keep before pruning oldest. 0 = keep all.
    Integer backupRetentionCount = 7

    // Directory to write backups into. Created if missing. Default: ./backups
    String backupDirectory = "./backups"

    @DecimalMin(value = "0", message = "GST rate cannot be negative")
    @DecimalMax(value = "100", message = "GST rate cannot exceed 100")
    BigDecimal gstRate                     // Optional: firm's default GST rate for invoices (if GST-registered); null if not applicable

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    Date lastAutoBackupAt

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    Date lastUpdated = new Date()
}
