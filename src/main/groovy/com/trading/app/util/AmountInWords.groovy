package com.trading.app.util

/** "INR Two Lakh Five Hundred Rupees Only.", as printed on an invoice. */
class AmountInWords {

    private static final String[] ONES = ["", "One", "Two", "Three", "Four", "Five", "Six", "Seven",
        "Eight", "Nine", "Ten", "Eleven", "Twelve", "Thirteen", "Fourteen", "Fifteen", "Sixteen",
        "Seventeen", "Eighteen", "Nineteen"]
    private static final String[] TENS = ["", "", "Twenty", "Thirty", "Forty", "Fifty", "Sixty",
        "Seventy", "Eighty", "Ninety"]

    // Indian numbering: crore / lakh / thousand / hundred
    private static String numberInWords(long n) {
        if (n == 0) return ""
        if (n >= 10000000) return "${numberInWords((long)(n / 10000000))} Crore ${numberInWords(n % 10000000)}".trim()
        if (n >= 100000)   return "${numberInWords((long)(n / 100000))} Lakh ${numberInWords(n % 100000)}".trim()
        if (n >= 1000)     return "${numberInWords((long)(n / 1000))} Thousand ${numberInWords(n % 1000)}".trim()
        if (n >= 100)      return "${numberInWords((long)(n / 100))} Hundred ${numberInWords(n % 100)}".trim()
        if (n >= 20)       return "${TENS[(int)(n / 10)]} ${ONES[(int)(n % 10)]}".trim()
        return ONES[(int) n]
    }

    static String amountInWords(BigDecimal amount) {
        def rounded = amount.setScale(2, java.math.RoundingMode.HALF_UP)
        long rupees = rounded.longValue()
        int paise = rounded.remainder(BigDecimal.ONE).movePointRight(2).intValue()
        if (rupees == 0 && paise == 0) return "INR Zero Rupees Only."
        def words = new StringBuilder("INR ")
        if (rupees > 0) words << numberInWords(rupees) << " Rupees"
        if (paise > 0) words << (rupees > 0 ? " and " : "") << numberInWords(paise) << " Paise"
        return words.append(" Only.").toString()
    }
}
