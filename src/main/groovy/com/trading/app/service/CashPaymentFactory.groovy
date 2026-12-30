package com.trading.app.service

import com.trading.app.dto.CashPaymentForm
import com.trading.app.entity.account.Account
import com.trading.app.entity.ledger.CashPayment
import com.trading.app.entity.party.Party
import com.trading.app.entity.ledger.PaymentMode
import com.trading.app.entity.ledger.PaymentType
import org.springframework.stereotype.Service

import java.math.RoundingMode
import java.time.LocalDate

@Service
class CashPaymentFactory {

    CashPayment build(CashPaymentForm form, Party party, Account account, LocalDate parsedDate) {
        return new CashPayment(
            party          : party,
            type           : PaymentType.valueOf(form.type),
            amount         : form.amount.setScale(2, RoundingMode.HALF_UP),
            paymentDate    : parsedDate,
            paymentMode    : PaymentMode.valueOf(form.paymentMode),
            description    : form.description,
            referenceNumber: form.referenceNumber,
            remarks        : form.remarks,
            account        : account
        )
    }
}
