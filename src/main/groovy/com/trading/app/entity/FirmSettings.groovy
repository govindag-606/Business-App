package com.trading.app.entity

import javax.persistence.*
import java.time.LocalDate

// Singleton entity — always uses id = 1L.
// Stores firm-level identity info. Opening cash lives in Account entity.
@Entity
class FirmSettings {

    @Id
    Long id = 1L

    String firmName  = "My Trading Firm"
    String ownerName = "Owner"

    // Financial year start — used by reports to default date ranges
    LocalDate financialYearStart = LocalDate.now().withMonth(4).withDayOfMonth(1)

    Date lastUpdated = new Date()
}
