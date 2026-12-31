package com.trading.app.controller

import com.trading.app.dto.TransactionFilterCriteria
import com.trading.app.service.TransactionExportService
import com.trading.app.service.TransactionExportValidator
import com.trading.app.service.TransactionFilterService
import com.trading.app.service.TransactionService
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import jakarta.servlet.http.HttpServletResponse

import java.time.LocalDate

@Controller
@RequestMapping("/transactions")
class TransactionExportController {

    private final TransactionService transactionService
    private final TransactionExportService exportService
    private final TransactionExportValidator exportValidator
    private final TransactionFilterService filterService

    TransactionExportController(TransactionService transactionService, TransactionExportService exportService, TransactionExportValidator exportValidator, TransactionFilterService filterService) {
        this.transactionService = transactionService
        this.exportService = exportService
        this.exportValidator = exportValidator
        this.filterService = filterService
    }

    @GetMapping("/export")
    @org.springframework.security.access.prepost.PreAuthorize("hasAuthority('CAP_EXPORT')")
    void exportTransactions(@RequestParam(name = "type", required = false) String type,
                           @RequestParam(name = "partyId", required = false) Long partyId,
                           @RequestParam(name = "fromDate", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
                           @RequestParam(name = "toDate", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
                           @RequestParam(name = "format", required = false, defaultValue = "csv") String format,
                           @RequestParam(name = "includePayments", required = false, defaultValue = "false") Boolean includePayments,
                           HttpServletResponse response) {
        exportValidator.validateDateRange(fromDate, toDate)
        exportValidator.validateFormat(format)

        def all = transactionService.getAllTransactions()
        def criteria = new TransactionFilterCriteria(type: type, partyId: partyId, fromDate: fromDate, toDate: toDate)
        all = filterService.filter(all, criteria)

        String csv = includePayments ? exportService.exportPaymentDetailsAsCsv(all) : exportService.exportTransactionsAsCsv(all)
        String filename = "transactions-${LocalDate.now()}.csv"

        response.setContentType("text/csv")
        response.setHeader("Content-Disposition", "attachment; filename=\"${filename}\"")
        response.getWriter().write(csv)
    }
}
