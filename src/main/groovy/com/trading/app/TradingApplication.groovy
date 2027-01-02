package com.trading.app

import com.trading.app.service.DataPortabilityService
import org.springframework.boot.SpringApplication
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.cache.annotation.EnableCaching
import org.springframework.scheduling.annotation.EnableScheduling

@SpringBootApplication
@EnableScheduling
@EnableCaching
class TradingApplication {
    static void main(String[] args) {
        // Before the database opens: after a restore that was cut off it may not open at all.
        String unfinished = DataPortabilityService.unfinishedRestore()
        if (unfinished) System.err.println(unfinished)
        SpringApplication.run(TradingApplication, args)
    }
}
