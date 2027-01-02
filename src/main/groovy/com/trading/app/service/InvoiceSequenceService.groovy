package com.trading.app.service

import com.trading.app.entity.ledger.InvoiceCounter
import com.trading.app.repository.FirmRepository
import com.trading.app.repository.InvoiceCounterRepository
import com.trading.app.security.TenantContext
import groovy.transform.PackageScope
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional

/**
 * Allocates monotonic invoice sequence numbers per (tenant, financial year).
 * Numbers never repeat; gaps are allowed if a transaction aborts after allocation.
 */
@Service
class InvoiceSequenceService {

    @PackageScope final InvoiceCounterRepository invoiceCounterRepository
    @Autowired FirmRepository firmRepository

    InvoiceSequenceService(InvoiceCounterRepository invoiceCounterRepository) {
        this.invoiceCounterRepository = invoiceCounterRepository
    }

    /**
     * Returns the next sequence number for the given financial year.
     * MANDATORY: must run inside a caller-opened transaction so the pessimistic lock
     * on InvoiceCounter releases on caller commit/rollback.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    Long nextForFinancialYear(String financialYear) {
        if (!financialYear?.trim()) {
            throw new IllegalArgumentException("Financial year is required to allocate an invoice sequence")
        }
        def counter = invoiceCounterRepository.findByFinancialYearForUpdate(financialYear).orElseGet { firstOfYear(financialYear) }
        counter.counter = (counter.counter ?: 0L) + 1L
        invoiceCounterRepository.save(counter)
        return counter.counter
    }

    /**
     * Take the per-year allocation lock WITHOUT consuming a number or writing a row, so a caller can run a
     * uniqueness check serialised against {@link #nextForFinancialYear}. Locks the year's counter row if it
     * exists, else the firm row (the same rows nextForFinancialYear locks). MANDATORY: the caller's
     * transaction holds the lock until it commits or rolls back.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    void lockForFinancialYear(String financialYear) {
        if (!financialYear?.trim()) return
        if (invoiceCounterRepository.findByFinancialYearForUpdate(financialYear).isEmpty()) {
            firmRepository.findByIdForUpdate(TenantContext.getUserId())
        }
    }

    // There is no row to lock yet, so two first bills of a year would both add one: the firm's row is locked instead,
    // and the second bill then finds the counter of the first.
    private InvoiceCounter firstOfYear(String financialYear) {
        firmRepository.findByIdForUpdate(TenantContext.getUserId())
        return invoiceCounterRepository.findByFinancialYearForUpdate(financialYear)
            .orElseGet { invoiceCounterRepository.save(new InvoiceCounter(financialYear: financialYear, counter: 0L)) }
    }

    /**
     * Non-allocating preview of what the next sequence would be.
     * For UI hints only — the actual allocation under concurrent writes may differ by a small amount.
     */
    @Transactional(readOnly = true)
    Long peekNextForFinancialYear(String financialYear) {
        if (!financialYear?.trim()) return 1L
        def counter = invoiceCounterRepository.findByFinancialYear(financialYear).orElse(null)
        return (counter?.counter ?: 0L) + 1L
    }
}
