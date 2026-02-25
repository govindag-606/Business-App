package com.trading.app.controller

import com.trading.app.entity.Party
import com.trading.app.service.PartyService
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.web.bind.annotation.*

@RestController
@RequestMapping("/api/parties")
class PartyController {

    @Autowired PartyService partyService

    @GetMapping
    List<Party> getAllParties() {
        partyService.getAllParties()
    }

    @PostMapping
    Party createParty(@RequestBody Party party) {
        partyService.createParty(party)
    }

}