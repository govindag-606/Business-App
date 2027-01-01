package com.trading.app.controller

import com.trading.app.service.*
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.web.bind.annotation.*

@RestController
@RequestMapping("/api")
class AjaxController {

    private static final Logger log = LoggerFactory.getLogger(AjaxController.class)

    private final PartyService partyService
    private final ProductService productService
    private final TransactionService transactionService
    private final CashPaymentService cashPaymentService
    private final InventoryService inventoryService

    AjaxController(PartyService partyService, ProductService productService, TransactionService transactionService, CashPaymentService cashPaymentService, InventoryService inventoryService) {
        this.partyService = partyService
        this.productService = productService
        this.transactionService = transactionService
        this.cashPaymentService = cashPaymentService
        this.inventoryService = inventoryService
    }

    @GetMapping("/parties/{id}/advance-balance")
    Map getPartyAdvanceBalance(@PathVariable("id") Long id) {
        try {
            if (!id || id <= 0) {
                return [error: "Invalid party ID", advanceBalance: 0.0]
            }
            [advanceBalance: partyService.getAdvanceBalance(id)]
        } catch (RuntimeException e) {
            log.warn("Error retrieving advance balance for party {}: {}", id, e.message)
            [error: "Could not load the advance balance.", advanceBalance: 0.0]
        } catch (Exception e) {
            log.error("Unexpected error retrieving advance balance for party {}: ", id, e)
            [error: "An unexpected error occurred.", advanceBalance: 0.0]
        }
    }

    @GetMapping("/products/{id}/stock")
    Map getProductStock(@PathVariable("id") Long id) {
        try {
            if (!id || id <= 0) {
                return [error: "Invalid product ID", quantity: 0, unit: "", productName: ""]
            }
            def product = productService.getById(id)
            [
                quantity   : inventoryService.getQuantity(product),
                unit       : product.unit,
                productName: product.name
            ]
        } catch (RuntimeException e) {
            log.warn("Error retrieving stock for product {}: {}", id, e.message)
            [error: "Could not load stock for this product.", quantity: 0, unit: "", productName: ""]
        } catch (Exception e) {
            log.error("Unexpected error retrieving stock for product {}: ", id, e)
            [error: "An unexpected error occurred.", quantity: 0, unit: "", productName: ""]
        }
    }

    @GetMapping("/transactions/{transactionId}/stock")
    Map getAvailableStockForEdit(@PathVariable("transactionId") Long transactionId,
                                 @RequestParam(name = "productId", required = false) Long productId) {
        try {
            if (!transactionId || transactionId <= 0) {
                return [error: "Invalid transaction ID"]
            }
            def transaction = transactionService.getById(transactionId)
            if (productId && productId <= 0) {
                return [error: "Invalid product ID"]
            }
            def product     = productId ? productService.getById(productId) : transaction.product
            return inventoryService.stockInfoForEdit(transactionId, product)
        } catch (RuntimeException e) {
            log.warn("Error retrieving available stock for edit - transaction {}, product {}: {}", transactionId, productId, e.message)
            [error: "Could not load available stock."]
        } catch (Exception e) {
            log.error("Unexpected error retrieving available stock for edit - transaction {}, product {}: ", transactionId, productId, e)
            [error: "An unexpected error occurred."]
        }
    }

    @GetMapping("/parties/{id}/available-advance")
    Map getAvailableAdvance(@PathVariable("id") Long id,
                            @RequestParam("transactionType") String transactionType,
                            @RequestParam(name = "dueAmount", required = false) BigDecimal dueAmount,
                            @RequestParam(name = "transactionId", required = false) Long transactionId) {
        try {
            cashPaymentService.calculateAvailableAdvance(id, dueAmount, transactionType, transactionId)
        } catch (Exception e) {
            log.warn("Error calculating available advance for party {}: {}", id, e.message)
            [availableAdvance: 0.0, maxAdvance: 0.0, error: "Could not calculate available advance."]
        }
    }
}
