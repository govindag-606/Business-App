package com.trading.app.service

import com.trading.app.entity.Expense
import com.trading.app.repository.ExpenseRepository
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate

@Service
@Transactional
class ExpenseService {

    @Autowired ExpenseRepository expenseRepository

    Expense createExpense(Expense expense) {
        expenseRepository.save(expense)
    }

    void deleteExpense(Long id) {
        expenseRepository.deleteById(id)
    }

    Expense getById(Long id) {
        expenseRepository.findById(id)
            .orElseThrow { new RuntimeException("Expense not found: $id") }
    }

    List<Expense> getAllExpenses() {
        expenseRepository.findAllByOrderByExpenseDateDesc()
    }

    // Summary for a date range — used by reports and dashboard
    Map getSummary(LocalDate from, LocalDate to) {
        def expenses = expenseRepository.findByExpenseDateBetween(from, to)

        def byCategory = expenses.groupBy { it.category }
        def categorySums = byCategory.collectEntries { cat, list ->
            [(cat): list.sum { it.amount } ?: 0.0]
        }

        BigDecimal ownerDrawings    = categorySums.getOrDefault("OWNER_DRAWING", 0.0)
        BigDecimal businessExpenses = (expenses.sum { it.amount } ?: 0.0) - ownerDrawings

        return [
            expenses        : expenses,
            total           : expenses.sum { it.amount } ?: 0.0,
            byCategory      : categorySums,
            ownerDrawings   : ownerDrawings,
            businessExpenses: businessExpenses
        ]
    }
}
