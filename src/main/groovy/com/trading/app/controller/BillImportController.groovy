package com.trading.app.controller

import com.trading.app.dto.BillDraftDTO
import com.trading.app.dto.BillImportForm
import com.trading.app.exception.ValidationException
import com.trading.app.service.AccountService
import com.trading.app.service.BillCommitService
import com.trading.app.service.BillImportService
import com.trading.app.service.ProductService
import com.trading.app.util.UnitOfMeasure
import jakarta.servlet.http.HttpSession
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.validation.BindingResult
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.ModelAttribute
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.multipart.MultipartFile
import org.springframework.web.servlet.mvc.support.RedirectAttributes

/**
 * Bill import: upload PDF, review extracted data, commit as transaction.
 * Draft is session-cached — no DB persistence between steps.
 */
@Controller
@RequestMapping("/transactions/import-bill")
@org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR') and hasAuthority('CAP_IMPORT_BILL')")
class BillImportController {

    private static final Logger log = LoggerFactory.getLogger(BillImportController.class)
    private static final String DRAFT_ATTR_PREFIX = "billDraft_"

    private final BillImportService billImportService
    private final BillCommitService billCommitService
    private final ProductService productService
    private final AccountService accountService

    BillImportController(BillImportService billImportService,
                         BillCommitService billCommitService,
                         ProductService productService,
                         AccountService accountService) {
        this.billImportService = billImportService
        this.billCommitService = billCommitService
        this.productService = productService
        this.accountService = accountService
    }

    @GetMapping
    String uploadForm() {
        return "bill-import-upload"
    }

    @PostMapping
    String uploadBill(@RequestParam("file") MultipartFile file,
                      HttpSession session,
                      RedirectAttributes redirectAttributes) {
        try {
            def draft = billImportService.parseBill(file)
            session.setAttribute(DRAFT_ATTR_PREFIX + draft.draftId, draft)
            return "redirect:/transactions/import-bill/${draft.draftId}/review"
        } catch (ValidationException e) {
            redirectAttributes.addFlashAttribute("error", e.message)
            return "redirect:/transactions/import-bill"
        } catch (Exception e) {
            log.error("Bill import failed", e)
            redirectAttributes.addFlashAttribute("error", "Bill import failed. Please check the file is a readable PDF or image and try again.")
            return "redirect:/transactions/import-bill"
        }
    }

    @GetMapping("/{draftId}/review")
    String reviewDraft(@org.springframework.web.bind.annotation.PathVariable String draftId,
                       HttpSession session,
                       Model model,
                       RedirectAttributes redirectAttributes) {
        def draft = session.getAttribute(DRAFT_ATTR_PREFIX + draftId) as BillDraftDTO
        if (!draft) {
            redirectAttributes.addFlashAttribute("error", "Draft expired. Please re-upload.")
            return "redirect:/transactions/import-bill"
        }
        model.addAttribute("draft", draft)
        def form = (model.getAttribute("form") ?: BillImportForm.of(draft)) as BillImportForm        // after a refusal: what was typed
        model.addAttribute("form", form.withSpares(draft))
        model.addAttribute("allProducts", productService.getAllProducts())
        model.addAttribute("accounts", accountService.getAssetAccounts())
        model.addAttribute("units", [spellings: UnitOfMeasure.SPELLINGS, kinds: UnitOfMeasure.KINDS])
        return "bill-import-review"
    }

    @PostMapping("/{draftId}/commit")
    String commitDraft(@org.springframework.web.bind.annotation.PathVariable String draftId,
                       @ModelAttribute("form") BillImportForm form,
                       BindingResult result,
                       HttpSession session,
                       RedirectAttributes redirectAttributes) {
        def draft = session.getAttribute(DRAFT_ATTR_PREFIX + draftId) as BillDraftDTO
        if (!draft) {
            redirectAttributes.addFlashAttribute("error", "This bill was already saved, or the page was open too long. Look in the bill list; if it is not there, upload it again.")
            return "redirect:/transactions/import-bill"
        }
        if (!draft.claim()) {
            redirectAttributes.addFlashAttribute("error", "This bill is already being saved. Look for it in the bill list.")
            return "redirect:/transactions"
        }
        try {
            if (result.hasErrors()) throw new ValidationException(unreadable(result.fieldError?.field))
            String saved = billCommitService.commit(draft, form)
            session.removeAttribute(DRAFT_ATTR_PREFIX + draftId)
            redirectAttributes.addFlashAttribute("success", saved)
            return "redirect:/transactions?type=${form.direction ?: ''}"
        } catch (ValidationException e) {
            return refused(draft, form, e.message, redirectAttributes)
        } catch (Exception e) {
            log.error("Bill commit failed", e)
            return refused(draft, form, "Could not save the imported bill. Please try again.", redirectAttributes)
        }
    }

    private static String refused(BillDraftDTO draft, BillImportForm form, String why, RedirectAttributes redirectAttributes) {
        draft.release()
        redirectAttributes.addFlashAttribute("error", why)
        redirectAttributes.addFlashAttribute("form", form)
        return "redirect:/transactions/import-bill/${draft.draftId}/review"
    }

    private static String unreadable(String field) {
        def line = field =~ /^lines\[(\d+)]/
        return line ? "Line ${(line[0][1] as int) + 1}: check the product, quantity and rate. Use numbers only." : "Check the amounts on this page. Use numbers only."
    }
}
