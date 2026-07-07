package com.trading.app

import com.trading.app.controller.TransactionController
import org.junit.jupiter.api.Test

import static org.junit.jupiter.api.Assertions.assertEquals

class AmountInWordsTest {

    @Test
    void convertsAmountsToIndianWords() {
        assertEquals("INR Seventeen Thousand Seven Hundred Rupees Only.",
            TransactionController.amountInWords(17700.00G))
        assertEquals("INR Zero Rupees Only.",
            TransactionController.amountInWords(0.0G))
        assertEquals("INR One Rupees Only.",
            TransactionController.amountInWords(1G))
        assertEquals("INR Ninety Nine Rupees and Fifty Paise Only.",
            TransactionController.amountInWords(99.50G))
        assertEquals("INR One Lakh Twenty Three Thousand Four Hundred Fifty Six Rupees Only.",
            TransactionController.amountInWords(123456G))
        assertEquals("INR One Crore Rupees Only.",
            TransactionController.amountInWords(10000000G))
        assertEquals("INR Twelve Crore Thirty Four Lakh Fifty Six Thousand Seven Hundred Eighty Nine Rupees Only.",
            TransactionController.amountInWords(123456789G))
    }
}
