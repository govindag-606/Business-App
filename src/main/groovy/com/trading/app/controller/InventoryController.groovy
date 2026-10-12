package com.trading.app.controller

import com.trading.app.service.ProductService
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping

@Controller
@RequestMapping("/inventory")
class InventoryController {

    private static final Logger log = LoggerFactory.getLogger(InventoryController.class)

    private final ProductService productService

    InventoryController(ProductService productService) {
        this.productService = productService
    }

    @GetMapping
    String inventory(Model model) {
        def data = productService.getProductWiseSummary()
        model.addAttribute("inventory",       data.stockSummary)
        model.addAttribute("totalValue",      data.totalValue)
        model.addAttribute("totalProducts",   data.totalProducts)
        model.addAttribute("productsInStock", data.productsInStock)
        return "inventory"
    }
}
