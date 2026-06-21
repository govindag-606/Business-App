package com.trading.app.service

import com.trading.app.entity.Quote
import com.trading.app.entity.QuoteStatus
import com.trading.app.entity.Transaction
import com.trading.app.repository.QuoteRepository
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.ProductRepository
import com.trading.app.repository.TransactionRepository
import com.trading.app.util.InputValidator
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

/**
 * QuoteService — manages product price quotes for parties.
 * Handles quote lifecycle: creation, validation, status updates, and conversion to transactions.
 */
@Service
class QuoteService {

    @Autowired QuoteRepository          quoteRepository
    @Autowired PartyRepository          partyRepository
    @Autowired ProductRepository        productRepository
    @Autowired TransactionRepository    transactionRepository
    @Autowired InputValidator           inputValidator
    @Autowired TransactionService       transactionService

    // ─── CREATE ──────────────────────────────────────────────────────────────

    /**
     * Create a new quote.
     * Validates party, product, quantity, rate, and validity dates.
     * Quote starts in DRAFT status until explicitly activated.
     */
    @Transactional
    Quote createQuote(Quote quote) {
        inputValidator.validateAmount(quote.quantity)
        inputValidator.validateAmount(quote.rate)

        // Validate dates
        if (quote.validUntil == null) {
            throw new RuntimeException("Quote validity period cannot be null")
        }
        if (quote.validUntil.isBefore(quote.quoteDate)) {
            throw new RuntimeException("Quote valid until date must be after quote date")
        }

        // Verify party exists
        def party = partyRepository.findById(quote.party?.id)
            .orElseThrow { new RuntimeException("Party not found: ${quote.party?.id}") }

        // Verify product exists
        def product = productRepository.findById(quote.product?.id)
            .orElseThrow { new RuntimeException("Product not found: ${quote.product?.id}") }

        // Set managed references
        quote.party = party
        quote.product = product
        quote.calculateAmount()

        return quoteRepository.save(quote)
    }

    // ─── READ ────────────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    Quote getById(Long id) {
        quoteRepository.findById(id).orElseThrow { new RuntimeException("Quote not found: $id") }
    }

    @Transactional(readOnly = true)
    List<Quote> getAllQuotes() {
        def quotes = quoteRepository.findAll()
        quotes.each { q ->
            q.party?.name
            q.product?.name
        }
        return quotes
    }

    @Transactional(readOnly = true)
    List<Quote> getQuotesByParty(Long partyId) {
        def quotes = quoteRepository.findByPartyIdOrderByQuoteDateDesc(partyId)
        quotes.each { q ->
            q.party?.name
            q.product?.name
        }
        return quotes
    }

    @Transactional(readOnly = true)
    List<Quote> getActiveQuotesByParty(Long partyId) {
        def quotes = quoteRepository.findValidQuotesByPartyId(partyId)
        quotes.each { q ->
            q.party?.name
            q.product?.name
        }
        return quotes
    }

    @Transactional(readOnly = true)
    List<Quote> getQuotesByProduct(Long productId) {
        def quotes = quoteRepository.findByProductIdOrderByQuoteDateDesc(productId)
        quotes.each { q ->
            q.party?.name
            q.product?.name
        }
        return quotes
    }

    @Transactional(readOnly = true)
    List<Quote> getQuotesByDateRange(LocalDate startDate, LocalDate endDate) {
        def quotes = quoteRepository.findByQuoteDateBetween(startDate, endDate)
        quotes.each { q ->
            q.party?.name
            q.product?.name
        }
        return quotes
    }

    // ─── UPDATE ──────────────────────────────────────────────────────────────

    /**
     * Update quote details (rate, quantity, notes, remarks).
     * Only allows updates to DRAFT and ACTIVE quotes.
     */
    @Transactional
    Quote updateQuote(Long id, Quote details) {
        def quote = getById(id)

        if (quote.status == QuoteStatus.CONVERTED || quote.status == QuoteStatus.ACCEPTED || quote.status == QuoteStatus.REJECTED) {
            throw new RuntimeException(
                "Cannot update quote in ${quote.status} status. " +
                "Only DRAFT and ACTIVE quotes can be modified."
            )
        }

        // Allow updates to core fields
        if (details.quantity != null && details.quantity > 0) {
            inputValidator.validateAmount(details.quantity)
            quote.quantity = details.quantity
        }
        if (details.rate != null && details.rate > 0) {
            inputValidator.validateAmount(details.rate)
            quote.rate = details.rate
        }
        if (details.validUntil != null) {
            if (details.validUntil.isBefore(quote.quoteDate)) {
                throw new RuntimeException("Quote valid until date must be after quote date")
            }
            quote.validUntil = details.validUntil
        }

        quote.notes = details.notes ?: quote.notes
        quote.remarks = details.remarks ?: quote.remarks
        quote.lastUpdated = new Date()

        return quoteRepository.save(quote)
    }

    /**
     * Activate a quote — marks it as ACTIVE so it can be quoted to the party.
     */
    @Transactional
    Quote activateQuote(Long id) {
        def quote = getById(id)

        if (quote.status != QuoteStatus.DRAFT) {
            throw new RuntimeException(
                "Cannot activate quote in ${quote.status} status. " +
                "Only DRAFT quotes can be activated."
            )
        }

        quote.status = QuoteStatus.ACTIVE
        quote.lastUpdated = new Date()

        return quoteRepository.save(quote)
    }

    /**
     * Accept a quote — marks it as ACCEPTED, ready for conversion to transaction.
     */
    @Transactional
    Quote acceptQuote(Long id) {
        def quote = getById(id)

        if (quote.status != QuoteStatus.ACTIVE) {
            throw new RuntimeException(
                "Cannot accept quote in ${quote.status} status. " +
                "Only ACTIVE quotes can be accepted."
            )
        }

        quote.status = QuoteStatus.ACCEPTED
        quote.lastUpdated = new Date()

        return quoteRepository.save(quote)
    }

    /**
     * Reject a quote — marks it as REJECTED, cannot be converted.
     */
    @Transactional
    Quote rejectQuote(Long id, String reason = null) {
        def quote = getById(id)

        if (quote.status == QuoteStatus.CONVERTED) {
            throw new RuntimeException(
                "Cannot reject quote already converted to transaction."
            )
        }

        quote.status = QuoteStatus.REJECTED
        if (reason) {
            quote.remarks = (quote.remarks ?: "") + " [REJECTED: $reason]"
        }
        quote.lastUpdated = new Date()

        return quoteRepository.save(quote)
    }

    /**
     * Convert accepted quote to a transaction.
     * Creates transaction with same party, product, quantity, and rate as quote.
     */
    @Transactional
    Transaction convertQuoteToTransaction(Long quoteId, BigDecimal advanceAmount = 0.0, Long accountId = null) {
        def quote = getById(quoteId)

        if (quote.status != QuoteStatus.ACCEPTED) {
            throw new RuntimeException(
                "Cannot convert quote in ${quote.status} status. " +
                "Only ACCEPTED quotes can be converted."
            )
        }

        if (quote.convertedTransaction != null) {
            throw new RuntimeException(
                "Quote already converted to transaction #${quote.convertedTransaction.id}"
            )
        }

        // Create transaction from quote
        def transaction = new Transaction(
            party: quote.party,
            product: quote.product,
            type: quote.quoteType,
            quantity: quote.quantity,
            rate: quote.rate,
            transactionDate: LocalDate.now(),
            remarks: "Converted from quote #$quoteId"
        )

        // Use TransactionService to create transaction (handles all validation and balance updates)
        def savedTransaction = transactionService.createTransaction(transaction, advanceAmount, accountId)

        // Link quote to transaction and mark as converted
        quote.convertedTransaction = savedTransaction
        quote.status = QuoteStatus.CONVERTED
        quote.lastUpdated = new Date()
        quoteRepository.save(quote)

        return savedTransaction
    }

    // ─── DELETE ──────────────────────────────────────────────────────────────

    /**
     * Delete a quote only if it's not converted.
     */
    @Transactional
    void deleteQuote(Long id) {
        def quote = getById(id)

        if (quote.status == QuoteStatus.CONVERTED) {
            throw new RuntimeException(
                "Cannot delete quote that has been converted to transaction. " +
                "Delete the transaction instead."
            )
        }

        quoteRepository.deleteById(id)
    }

    // ─── MAINTENANCE ─────────────────────────────────────────────────────────

    /**
     * Automatically expire quotes that are past their valid until date.
     * Called periodically (e.g., scheduled job) to keep quote statuses current.
     */
    @Transactional
    int expireOldQuotes() {
        def expiredQuotes = quoteRepository.findExpiredQuotes()
        expiredQuotes.each { q ->
            q.status = QuoteStatus.EXPIRED
            q.lastUpdated = new Date()
        }
        quoteRepository.saveAll(expiredQuotes)
        return expiredQuotes.size()
    }

    /**
     * Get summary statistics for quotes.
     */
    @Transactional(readOnly = true)
    Map getQuoteStatistics() {
        return [
            totalQuotes: quoteRepository.count(),
            draftQuotes: quoteRepository.countByStatus(QuoteStatus.DRAFT),
            activeQuotes: quoteRepository.countByStatus(QuoteStatus.ACTIVE),
            acceptedQuotes: quoteRepository.countByStatus(QuoteStatus.ACCEPTED),
            rejectedQuotes: quoteRepository.countByStatus(QuoteStatus.REJECTED),
            expiredQuotes: quoteRepository.countByStatus(QuoteStatus.EXPIRED),
            convertedQuotes: quoteRepository.countByStatus(QuoteStatus.CONVERTED)
        ]
    }
}
