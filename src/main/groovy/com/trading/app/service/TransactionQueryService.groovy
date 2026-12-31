package com.trading.app.service

import com.trading.app.dto.TransactionDTO
import com.trading.app.entity.ledger.Transaction
import com.trading.app.exception.InvalidTransactionException
import com.trading.app.repository.TransactionRepository
import groovy.transform.PackageScope
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

import java.time.LocalDate
import java.time.LocalDateTime

/**
 * NEW7 (owner-approved 2026-12-30): read-only transaction queries extracted from
 * TransactionService. Keeps the write-path service focused and lets reports /
 * controllers depend on this slim bean instead.
 *
 * TransactionService exposes the same methods as thin delegators so existing
 * callers (TransactionController, TransactionPaymentController, …) need no change.
 */
@Service
class TransactionQueryService {

    @PackageScope final TransactionRepository transactionRepository
    @PackageScope final DocumentService documentService

    TransactionQueryService(TransactionRepository transactionRepository,
                            DocumentService documentService) {
        this.transactionRepository = transactionRepository
        this.documentService = documentService
    }

    @Transactional(readOnly = true)
    List<TransactionDTO> getAllTransactions() {
        def transactions = transactionRepository.findAllByOrderByTransactionDateDesc()
        transactions.each { t ->
            t.paymentHistory?.size()
            t.paymentHistory?.each { p -> p.account?.accountHolderName }
            t.updatePaymentState()
        }
        def dtos = transactions.collect { new TransactionDTO(it, it.paymentHistory?.size() ?: 0) }
        decoratePrimaryBillFlag(dtos)
        return dtos
    }

    @Transactional(readOnly = true)
    Transaction findById(Long id) {
        transactionRepository.findById(id).orElse(null)
    }

    @Transactional(readOnly = true)
    TransactionDTO getById(Long id) {
        def t = transactionRepository.findById(id)
            .orElseThrow { new InvalidTransactionException("Transaction not found: $id") }
        t.paymentHistory?.size()
        t.paymentHistory?.each { p -> p.account?.accountHolderName }
        t.updatePaymentState()
        def dto = new TransactionDTO(t, t.paymentHistory?.size() ?: 0)
        dto.hasPrimaryBill = documentService.getPrimaryBill(id) != null
        return dto
    }

    @Transactional(readOnly = true)
    List<TransactionDTO> findByDateRange(LocalDate fromDate, LocalDate toDate) {
        LocalDateTime startOfDay = fromDate.atStartOfDay()
        LocalDateTime endOfDay = toDate.plusDays(1).atStartOfDay()
        def transactions = transactionRepository.findByTransactionDateBetweenWithPayments(startOfDay, endOfDay)
        transactions.each { t -> t.updatePaymentState() }
        def dtos = transactions.collect { new TransactionDTO(it, it.paymentHistory?.size() ?: 0) }
        decoratePrimaryBillFlag(dtos)
        return dtos
    }

    @Transactional(readOnly = true)
    Long countTransactionsForUser() {
        transactionRepository.count()
    }

    /** One batch query marks dtos that have a stored primary bill (avoids N+1 on list pages). */
    private void decoratePrimaryBillFlag(List<TransactionDTO> dtos) {
        if (!dtos) return
        def ids = dtos.collect { it.id }.findAll { it != null }
        if (!ids) return
        def withBill = documentService.findTxnIdsWithPrimaryBill(ids)
        dtos.each { it.hasPrimaryBill = withBill.contains(it.id) }
    }
}
