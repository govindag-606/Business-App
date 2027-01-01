package com.trading.app

import com.trading.app.util.AmountInWords
import org.junit.jupiter.api.Test

import static org.junit.jupiter.api.Assertions.assertEquals

class AmountInWordsTest {

    @Test
    void convertsAmountsToIndianWords() {
        assertEquals("INR Seventeen Thousand Seven Hundred Rupees Only.",
            AmountInWords.amountInWords(17700.00G))
        assertEquals("INR Zero Rupees Only.",
            AmountInWords.amountInWords(0.0G))
        assertEquals("INR One Rupees Only.",
            AmountInWords.amountInWords(1G))
        assertEquals("INR Ninety Nine Rupees and Fifty Paise Only.",
            AmountInWords.amountInWords(99.50G))
        assertEquals("INR One Lakh Twenty Three Thousand Four Hundred Fifty Six Rupees Only.",
            AmountInWords.amountInWords(123456G))
        assertEquals("INR One Crore Rupees Only.",
            AmountInWords.amountInWords(10000000G))
        assertEquals("INR Twelve Crore Thirty Four Lakh Fifty Six Thousand Seven Hundred Eighty Nine Rupees Only.",
            AmountInWords.amountInWords(123456789G))
    }
}
