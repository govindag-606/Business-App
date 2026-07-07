package com.trading.app.controller

import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

// Browsers and tooling (e.g. Chrome DevTools) probe /.well-known/* on every host.
// A real mapping returning 404 keeps these probes out of the PageNotFound WARN log,
// so that log stays a reliable signal for genuinely broken links.
@RestController
class WellKnownController {

    @GetMapping("/.well-known/**")
    ResponseEntity<Void> wellKnownProbe() {
        ResponseEntity.notFound().build()
    }
}
