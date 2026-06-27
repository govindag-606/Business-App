package com.trading.app.entity

import jakarta.persistence.*
import org.springframework.format.annotation.DateTimeFormat
import java.time.LocalDate

// Singleton entity — always uses id = 1L.
// Stores firm-level identity info. Opening cash lives in Account entity.
@Entity
@Table(name = "firm_settings", uniqueConstraints = @UniqueConstraint(columnNames = "id", name = "uk_firm_settings_singleton"))
class FirmSettings {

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

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    Date lastAutoBackupAt

    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    @Temporal(TemporalType.TIMESTAMP)
    Date lastUpdated = new Date()
}
