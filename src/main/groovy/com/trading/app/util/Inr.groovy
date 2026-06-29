package com.trading.app.util

import org.springframework.stereotype.Component

import java.math.RoundingMode

// Thymeleaf-callable Indian-style number formatter (lakh/crore: 1,23,45,678.00).
// Used as @inr.fmt(value). JDK's NumberFormat for en-IN does NOT give 3-2-2
// grouping (returns Western 3-3-3), and Thymeleaf's #numbers.formatDecimal
// hardcodes groupingSize=3 — so we group by hand.
@Component("inr")
class Inr {

    String fmt(Number value) {
        if (value == null) return "0.00"

        BigDecimal bd = new BigDecimal(value.toString())
            .setScale(2, RoundingMode.HALF_UP)
        boolean neg = bd.signum() < 0
        String s = bd.abs().toPlainString()
        int dot = s.indexOf('.')
        String intPart = dot >= 0 ? s.substring(0, dot) : s
        String decPart = dot >= 0 ? s.substring(dot) : ".00"

        String grouped
        int n = intPart.length()
        if (n <= 3) {
            grouped = intPart
        } else {
            // last three digits, then groups of two going left
            String last3 = intPart.substring(n - 3)
            String head  = intPart.substring(0, n - 3)
            List<String> pairs = []
            int i = head.length()
            while (i > 2) {
                pairs.add(0, head.substring(i - 2, i))
                i -= 2
            }
            if (i > 0) pairs.add(0, head.substring(0, i))
            grouped = pairs.join(',') + ',' + last3
        }
        return (neg ? '-' : '') + grouped + decPart
    }
}
