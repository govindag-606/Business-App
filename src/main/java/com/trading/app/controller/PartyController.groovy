package com.trading.app.controller

import com.trading.app.entity.Party
import com.trading.app.service.TradingService
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.web.bind.annotation.*

@RestController
@RequestMapping("/api/parties")
class PartyController {

    @Autowired TradingService tradingService

    @GetMapping
    List<Party> getAllParties() {
        tradingService.getAllParties()
    }

    @PostMapping
    Party createParty(@RequestBody Party party) {
        tradingService.createParty(party)
    }

    @GetMapping("/{id}/net-position")
    Map getNetPosition(@PathVariable Long id,
                      @RequestParam(required = false) String fromDate,
                      @RequestParam(required = false) String toDate) {

        def from = fromDate ? LocalDate.parse(fromDate) : LocalDate.now().minusDays(30)
        def to = toDate ? LocalDate.parse(toDate) : LocalDate.now()

        tradingService.calculateNetPosition(id, from, to)
    }
}