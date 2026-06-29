package com.trading.app.controller

import com.trading.app.entity.Product
import com.trading.app.service.ProductService
import com.trading.app.util.InputValidator
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.validation.BindingResult
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes
import jakarta.validation.Valid

@Controller
@RequestMapping("/products")
class ProductController {

    private static final Logger log = LoggerFactory.getLogger(ProductController.class)

    private final ProductService productService
    private final InputValidator inputValidator

    ProductController(ProductService productService, InputValidator inputValidator) {
        this.productService = productService
        this.inputValidator = inputValidator
    }

    @GetMapping
    String products(Model model) {
        model.addAttribute("products", productService.getAllProducts())
        return "products"
    }

    @GetMapping("/new")
    String newProductForm(Model model) {
        model.addAttribute("product", new Product())
        return "product-form"
    }

    @PostMapping
    String createProduct(@Valid @ModelAttribute("product") Product product, BindingResult bindingResult,
                         @RequestParam(name = "openingStockTotal", required = false) BigDecimal openingStockTotal,
                         RedirectAttributes redirectAttributes) {
        if (bindingResult.hasErrors()) {
            redirectAttributes.addFlashAttribute("error", "Validation failed: " + bindingResult.allErrors.collect { it.defaultMessage }.join(", "))
            return "redirect:/products/new"
        }
        try {
            deriveOpeningRate(product, openingStockTotal)
            inputValidator.validateProduct(product)
            productService.createProduct(product)
            redirectAttributes.addFlashAttribute("success", "Product created successfully.")
        } catch (RuntimeException e) {
            log.error("Error creating product: {}", e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
            return "redirect:/products"
        } catch (Exception e) {
            log.error("Unexpected error creating product: ", e)
            redirectAttributes.addFlashAttribute("error", "An unexpected error occurred. Please try again.")
            return "redirect:/products"
        }
        return "redirect:/products"
    }

    @GetMapping("/{id}/edit")
    String editProductForm(@PathVariable("id") Long id, Model model) {
        model.addAttribute("product", productService.getById(id))
        return "product-form"
    }

    @PostMapping("/{id}")
    String updateProduct(@PathVariable("id") Long id, @Valid @ModelAttribute("product") Product details, BindingResult bindingResult,
                         @RequestParam(name = "openingStockTotal", required = false) BigDecimal openingStockTotal,
                         RedirectAttributes redirectAttributes) {
        if (bindingResult.hasErrors()) {
            redirectAttributes.addFlashAttribute("error", "Validation failed: " + bindingResult.allErrors.collect { it.defaultMessage }.join(", "))
            return "redirect:/products/${id}/edit"
        }
        try {
            inputValidator.validateId(id, "product")
            deriveOpeningRate(details, openingStockTotal)
            inputValidator.validateProduct(details)
            productService.updateProduct(id, details)
            redirectAttributes.addFlashAttribute("success", "Product updated successfully.")
        } catch (RuntimeException e) {
            log.error("Error updating product {}: {}", id, e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
            return "redirect:/products"
        } catch (Exception e) {
            log.error("Unexpected error updating product {}: ", id, e)
            redirectAttributes.addFlashAttribute("error", "An unexpected error occurred. Please try again.")
            return "redirect:/products"
        }
        return "redirect:/products"
    }

    // If user provided a total amount, derive per-unit rate server-side
    // (canonical source of truth — overrides any rate posted by the form).
    private static void deriveOpeningRate(Product product, BigDecimal openingStockTotal) {
        if (openingStockTotal == null) return
        BigDecimal qty = product.openingStock ?: 0.0
        product.openingStockRate = qty > 0 ? (openingStockTotal / qty) : 0.0
    }

    @GetMapping("/{id}/delete")
    String deleteProduct(@PathVariable("id") Long id, RedirectAttributes redirectAttributes) {
        try {
            inputValidator.validateId(id, "product")
            productService.deleteProduct(id)
            redirectAttributes.addFlashAttribute("success", "Product deleted successfully.")
        } catch (RuntimeException e) {
            log.error("Error deleting product {}: {}", id, e.message)
            redirectAttributes.addFlashAttribute("error", e.message)
        } catch (Exception e) {
            log.error("Unexpected error deleting product {}: ", id, e)
            redirectAttributes.addFlashAttribute("error", "An unexpected error occurred. Please try again.")
        }
        return "redirect:/products"
    }
}
