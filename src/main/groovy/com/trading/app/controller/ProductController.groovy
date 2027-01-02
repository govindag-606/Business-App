package com.trading.app.controller

import com.trading.app.entity.Product
import com.trading.app.service.HsnList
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
    private final HsnList hsnList

    ProductController(ProductService productService, InputValidator inputValidator, HsnList hsnList) {
        this.productService = productService
        this.hsnList = hsnList
        this.inputValidator = inputValidator
    }

    // NEW-L (owner-approved 2026-12-30): whitelist request-bindable fields so a crafted
    // form body cannot set firmId, id, version or any derived field on Product.
    @org.springframework.web.bind.annotation.InitBinder("product")
    void initProductBinder(org.springframework.web.bind.WebDataBinder binder) {
        binder.setAllowedFields(
            "name", "hsnCode", "gstRate", "unit",
            "openingStock", "openingStockRate", "minStockLevel"
        )
    }

    @GetMapping
    String products(Model model) {
        def products = productService.getAllProducts()
        model.addAttribute("products", products)
        model.addAttribute("stockByProductId", productService.getQuantitiesByProductId(products*.id))
        return "products"
    }

    @GetMapping("/new")
    String newProductForm(@RequestParam(name = "name", required = false) String name,
                          @RequestParam(name = "hsnCode", required = false) String hsnCode,
                          @RequestParam(name = "gstRate", required = false) BigDecimal gstRate,
                          Model model) {
        def product = new Product()
        if (name?.trim()) product.name = name.trim().take(255)
        if (hsnCode?.trim()) product.hsnCode = hsnCode.trim().take(8)
        if (gstRate != null && gstRate >= 0.0G && gstRate <= 100.0G) product.gstRate = gstRate
        model.addAttribute("product", product)
        return "product-form"
    }

    /** For the HSN field: part of a code, or words like "soya oil". */
    @GetMapping(value = "/hsn", produces = "application/json")
    @ResponseBody
    List<Map<String, String>> hsnCodes(@RequestParam(name = "q", defaultValue = "") String q) {
        return hsnList.find(q.take(100))
    }

    @PostMapping
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String createProduct(@Valid @ModelAttribute("product") Product product, BindingResult bindingResult,
                         @RequestParam(name = "openingStockTotal", required = false) BigDecimal openingStockTotal,
                         RedirectAttributes redirectAttributes) {
        if (bindingResult.hasErrors()) {
            redirectAttributes.addFlashAttribute("error", "Validation failed: " + bindingResult.allErrors.collect { it.defaultMessage }.join(", "))
            return "redirect:/products/new"
        }
        deriveOpeningRate(product, openingStockTotal)
        inputValidator.validateProduct(product)
        productService.createProduct(product)
        redirectAttributes.addFlashAttribute("success", "Product created successfully.")
        return "redirect:/products"
    }

    // JSON create for inline add-product from bill-import review (no page reload).
    // ponytail: mirrors createProduct() minus opening stock — bill import doesn't set it.
    @PostMapping(value = "/api", consumes = "application/json", produces = "application/json")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    @ResponseBody
    Map createProductJson(@RequestBody Map body) {
        try {
            def product = new Product()
            product.name = (body?.name as String)?.trim()
            product.unit = ((body?.unit as String)?.trim() ?: "KG")
            String hsn = (body?.hsnCode as String)?.trim()
            if (hsn) product.hsnCode = hsn
            if (body?.gstRate != null && body.gstRate.toString().trim() != '') {
                BigDecimal g = new BigDecimal(body.gstRate.toString())
                if (g < 0.0G || g > 100.0G) {
                    return [error: "GST rate must be between 0 and 100"]
                }
                product.gstRate = g
            }
            inputValidator.validateProduct(product)
            def saved = productService.createProduct(product)
            return [id: saved.id, name: saved.name, unit: saved.unit,
                    gstRate: saved.gstRate, hsnCode: saved.hsnCode]
        } catch (Exception e) {
            log.warn("Inline product create failed: {}", e.message)
            return [error: (e.message ?: "Failed to create product")]
        }
    }

    @GetMapping("/{id}/edit")
    String editProductForm(@PathVariable("id") Long id, Model model) {
        model.addAttribute("product", productService.getById(id))
        return "product-form"
    }

    @PostMapping("/{id}")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String updateProduct(@PathVariable("id") Long id, @Valid @ModelAttribute("product") Product details, BindingResult bindingResult,
                         @RequestParam(name = "openingStockTotal", required = false) BigDecimal openingStockTotal,
                         RedirectAttributes redirectAttributes) {
        if (bindingResult.hasErrors()) {
            redirectAttributes.addFlashAttribute("error", "Validation failed: " + bindingResult.allErrors.collect { it.defaultMessage }.join(", "))
            return "redirect:/products/${id}/edit"
        }
        inputValidator.validateId(id, "product")
        deriveOpeningRate(details, openingStockTotal)
        inputValidator.validateProduct(details)
        productService.updateProduct(id, details)
        redirectAttributes.addFlashAttribute("success", "Product updated successfully.")
        return "redirect:/products"
    }

    // If user provided a total amount, derive per-unit rate server-side
    // (canonical source of truth — overrides any rate posted by the form).
    private static void deriveOpeningRate(Product product, BigDecimal openingStockTotal) {
        if (openingStockTotal == null) return
        BigDecimal qty = product.openingStock ?: 0.0
        product.openingStockRate = qty > 0 ? (openingStockTotal / qty) : 0.0
    }

    @PostMapping("/{id}/delete")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_ADMIN')")
    String deleteProduct(@PathVariable("id") Long id, RedirectAttributes redirectAttributes) {
        inputValidator.validateId(id, "product")
        productService.deleteProduct(id)
        redirectAttributes.addFlashAttribute("success", "Product deleted successfully.")
        return "redirect:/products"
    }
}
