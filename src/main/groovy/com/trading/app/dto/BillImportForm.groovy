package com.trading.app.dto

import com.trading.app.entity.ledger.TransactionType

/** The review page of an imported bill as the user sends it. */
class BillImportForm implements Serializable {
    TransactionType direction
    boolean verified
    boolean confirmNewParty
    String partyName
    String partyGstin
    BigDecimal openingBalance = 0.0G
    String invoiceNumber
    String invoiceDate
    BigDecimal paidAmount = 0.0G
    Long initialAccountId
    List<Line> lines = []            // same order as the lines of the draft; one line when nothing could be read; then the spare ones

    /** Empty lines at the end, hidden until the owner adds one that the app missed on the bill. */
    private static final int SPARE = 5

    static int mostLines(BillDraftDTO draft) { Math.max(draft.lines.size(), 1) + SPARE }

    BillImportForm withSpares(BillDraftDTO draft) {
        while (lines.size() < mostLines(draft)) lines << new Line()
        return this
    }

    static class Line implements Serializable {
        boolean take                 // unticked = left out
        boolean right                // "these figures are right", although they do not give the amount on the bill
        Long productId
        BigDecimal quantity
        String unit                  // the unit these figures are in, null when the bill has none
        BigDecimal rate
        BigDecimal discount          // in rupees, before GST
        BigDecimal gstRate
        String description
    }

    static BillImportForm of(BillDraftDTO draft) {
        def lines = draft.lines.collect {
            new Line(take: true, productId: it.productId, quantity: it.quantity, unit: it.unit, rate: it.rate, discount: it.discount, gstRate: it.gstRate, description: it.description)
        }
        return new BillImportForm(direction: draft.direction, partyName: draft.partyName, partyGstin: draft.partyGstin,
            invoiceNumber: draft.invoiceNumber, invoiceDate: draft.invoiceDate?.toString(), lines: lines ?: [new Line(take: true)])
    }
}
