package com.trading.app.service

import com.trading.app.entity.*
import com.trading.app.repository.*
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
@Transactional(readOnly = true)
class SearchService {

    @Autowired TransactionRepository transactionRepository
    @Autowired PartyRepository partyRepository
    @Autowired ProductRepository productRepository
    @Autowired ExpenseRepository expenseRepository

    List<SearchResult> search(String query) {
        if (!query || query.trim().isEmpty()) return []

        String searchTerm = "%${query.toLowerCase()}%"
        List<SearchResult> results = []

        // Search Transactions
        transactionRepository.findAll().findAll { t ->
            t.id.toString().contains(query) ||
            t.party?.name?.toLowerCase()?.contains(query.toLowerCase()) ||
            t.product?.name?.toLowerCase()?.contains(query.toLowerCase()) ||
            t.invoiceNumber?.toLowerCase()?.contains(query.toLowerCase()) ||
            t.remarks?.toLowerCase()?.contains(query.toLowerCase()) ||
            t.notes?.toLowerCase()?.contains(query.toLowerCase())
        }.each { t ->
            results << new SearchResult(
                type: "Transaction",
                id: t.id,
                title: "${t.type} - ${t.party?.name ?: 'N/A'}",
                description: "${t.product?.name ?: 'N/A'} • ₹${t.amount} • ${t.status}",
                link: "/transactions/${t.id}/edit",
                date: t.transactionDate
            )
        }

        // Search Parties
        partyRepository.findAll().findAll { p ->
            p.id.toString().contains(query) ||
            p.name?.toLowerCase()?.contains(query.toLowerCase())
        }.each { p ->
            results << new SearchResult(
                type: "Party",
                id: p.id,
                title: p.name,
                description: "${p.type} • Outstanding: ₹${p.outstandingBalance ?: 0}",
                link: "/parties/${p.id}",
                date: p.dateCreated
            )
        }

        // Search Products
        productRepository.findAll().findAll { prod ->
            prod.id.toString().contains(query) ||
            prod.name?.toLowerCase()?.contains(query.toLowerCase())
        }.each { prod ->
            results << new SearchResult(
                type: "Product",
                id: prod.id,
                title: prod.name,
                description: "${prod.unit} • ₹${prod.rate}",
                link: "/products",
                date: prod.dateCreated
            )
        }

        // Search Expenses
        try {
            expenseRepository.findAll().findAll { e ->
                e.id.toString().contains(query) ||
                e.description?.toLowerCase()?.contains(query.toLowerCase())
            }.each { e ->
                results << new SearchResult(
                    type: "Expense",
                    id: e.id,
                    title: e.description,
                    description: "${e.category} • ₹${e.amount}",
                    link: "/expenses",
                    date: e.dateCreated
                )
            }
        } catch (Exception ignored) {
            // Expense repo may not exist
        }

        return results.sort { a, b -> b.date?.compareTo(a.date ?: new Date()) ?: 0 }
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
