package com.trading.app.service
import groovy.transform.PackageScope

import com.trading.app.dto.PartyDTO
import com.trading.app.entity.*
import com.trading.app.entity.account.*
import com.trading.app.entity.party.*
import com.trading.app.entity.ledger.*
import com.trading.app.repository.*
import com.trading.app.util.Inr
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
@Transactional(readOnly = true)
class SearchService {

    private static final Logger log = LoggerFactory.getLogger(SearchService.class)
    private static final int MAX_RESULTS = 100  // Pagination: max results to prevent memory overload

    @PackageScope final TransactionRepository transactionRepository
    @PackageScope final PartyRepository partyRepository
    @PackageScope final ProductRepository productRepository
    @PackageScope final ExpenseRepository expenseRepository
    @PackageScope final PartyBalanceService partyBalanceService

    SearchService(TransactionRepository transactionRepository, PartyRepository partyRepository, ProductRepository productRepository, ExpenseRepository expenseRepository, PartyBalanceService partyBalanceService) {
        this.transactionRepository = transactionRepository
        this.partyRepository = partyRepository
        this.productRepository = productRepository
        this.expenseRepository = expenseRepository
        this.partyBalanceService = partyBalanceService
    }

    /**
     * Global search across all entities using database-side queries.
     * Works with any datasource (H2, PostgreSQL, MySQL, SQLite, Oracle, etc.)
     * Uses LIKE + LOWER() for case-insensitive search (compatible across all DBs).
     * Queries execute at DB layer, preventing N+1 and memory overload.
     * Escapes LIKE special chars (% and _) to prevent wildcard injection.
     */
    List<SearchResult> search(String query) {
        if (!query || query.trim().isEmpty()) return []

        query = query.trim()
        // Escape LIKE special chars: % and _ become literals, not wildcards
        // Use backslash as escape character for SQL LIKE ESCAPE clause
        String escapedQuery = query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        List<SearchResult> results = []

        try {
            // DB-side queries (LIKE/CONCAT work on all datasources)
            // Note: repositories receive escapedQuery with wildcard chars escaped
            transactionRepository.searchByQuery(escapedQuery).take(MAX_RESULTS).each { t ->
                results << new SearchResult(
                    type: "Transaction",
                    id: t.id,
                    title: "${t.type == TransactionType.SALE ? 'Sale' : 'Purchase'} - ${t.party?.name ?: 'N/A'}",
                    description: "${t.billNumber ? "No. ${t.billNumber} • " : ''}${t.product?.name ?: 'N/A'} • ${t.cancelledAt != null ? 'Cancelled' : '₹' + t.amount}",
                    link: "/transactions/${t.id}/edit",
                    date: java.sql.Timestamp.valueOf(t.transactionDate)
                )
            }

            partyRepository.searchByQuery(escapedQuery).take(MAX_RESULTS).each { p ->
                results << new SearchResult(
                    type: "Party",
                    id: p.id,
                    title: p.name,
                    description: "${p.type.name().toLowerCase().capitalize()} • ${balanceText(partyBalanceService.withFreshBalance(p))}",
                    link: "/parties/${p.id}/summary",
                    date: p.dateCreated
                )
            }

            productRepository.searchByQuery(escapedQuery).take(MAX_RESULTS).each { prod ->
                results << new SearchResult(
                    type: "Product",
                    id: prod.id,
                    title: prod.name,
                    description: "Sold in ${prod.unit} • GST ${prod.gstRate ?: 0}%",
                    link: "/products/${prod.id}/edit",
                    date: prod.dateCreated
                )
            }

            expenseRepository.searchByQuery(escapedQuery).take(MAX_RESULTS).each { e ->
                results << new SearchResult(
                    type: "Expense",
                    id: e.id,
                    title: e.description,
                    description: "${e.category} • ₹${e.amount}",
                    link: "/expenses/${e.id}/edit",
                    date: java.sql.Timestamp.valueOf(e.expenseDate.atStartOfDay())
                )
            }
        } catch (Exception e) {
            log.error("Search failed for query '{}'", query, e)
            throw e     // SearchController tells the user; an empty list would read as "not found"
        }

        // Sort by date (newest first)
        return results.sort { a, b -> b.date?.compareTo(a.date ?: new Date()) ?: 0 }.take(MAX_RESULTS)
    }

    private static String balanceText(PartyDTO party) {
        BigDecimal due = party.netBalance      // + = they owe us
        if (due.signum() == 0) return "Settled"
        return due.signum() > 0 ? "You will receive ₹${new Inr().fmt(due)}" : "You have to pay ₹${new Inr().fmt(due.abs())}"
    }

    static class SearchResult {
        String type
        Long id
        String title
        String description
        String link
        Date date
    }
}
