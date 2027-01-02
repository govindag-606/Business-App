package com.trading.app.controller

import com.trading.app.entity.ledger.NoteType
import com.trading.app.entity.ledger.TransactionType
import com.trading.app.exception.ValidationException
import com.trading.app.repository.PartyRepository
import com.trading.app.repository.TransactionRepository
import com.trading.app.service.CreditDebitNoteService
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.*
import org.springframework.web.servlet.mvc.support.RedirectAttributes

import java.time.LocalDate

@Controller
@RequestMapping("/credit-debit-notes")
class CreditDebitNoteController {

    private static final Logger log = LoggerFactory.getLogger(CreditDebitNoteController.class)

    private final CreditDebitNoteService noteService
    private final PartyRepository partyRepository
    private final TransactionRepository transactionRepository

    CreditDebitNoteController(CreditDebitNoteService noteService,
                              PartyRepository partyRepository,
                              TransactionRepository transactionRepository) {
        this.noteService = noteService
        this.partyRepository = partyRepository
        this.transactionRepository = transactionRepository
    }

    @GetMapping
    String list(@RequestParam(required = false) String type, Model model) {
        def notes = (type == null || type.isBlank())
            ? noteService.listAll()
            : noteService.listByType(NoteType.valueOf(type.toUpperCase()))
        model.addAttribute("notes", notes)
        model.addAttribute("billNumbers", transactionRepository.findAllById(notes*.originalTransactionId.findAll().unique())
            .collectEntries { [(it.id): it.billNumber ?: "#${it.id}".toString()] })
        model.addAttribute("filterType", type ?: "ALL")
        return "credit-debit-notes"
    }

    @GetMapping("/new")
    String newForm(@RequestParam(required = false) String type,
                   @RequestParam(required = false) Long originalTransactionId,
                   Model model) {
        NoteType resolved = type ? NoteType.valueOf(type.toUpperCase()) : NoteType.CREDIT
        model.addAttribute("noteType", resolved.name())
        // Hide the internal walk-in party from the dropdown — a credit/debit note needs a named,
        // trackable party (walk-in customers have no identity to settle against).
        model.addAttribute("parties", partyRepository.findAll().findAll { !it.isWalkIn })
        def side = resolved == NoteType.CREDIT ? TransactionType.SALE : TransactionType.PURCHASE
        model.addAttribute("transactions", transactionRepository.findAllByOrderByTransactionDateDesc()
            .findAll { it.type == side && it.amount > it.notedAmount })      // a cancelled bill has amount 0
        model.addAttribute("originalTransactionId", originalTransactionId)
        model.addAttribute("today", LocalDate.now())
        return "credit-debit-note-form"
    }

    @PostMapping
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String create(@RequestParam String noteType,
                  @RequestParam(required = false) Long originalTransactionId,
                  @RequestParam(required = false) Long partyId,
                  @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate noteDate,
                  @RequestParam BigDecimal amount,
                  @RequestParam String reason,
                  @RequestParam(required = false) BigDecimal quantity,
                  RedirectAttributes redirectAttributes) {
        try {
            def note = noteService.createNote(
                NoteType.valueOf(noteType.toUpperCase()),
                originalTransactionId,
                partyId,
                noteDate,
                amount,
                reason,
                quantity
            )
            redirectAttributes.addFlashAttribute("success", "Note ${note.noteNumber} saved.")
            String late = noteService.lateGstWarning(note)
            if (late) redirectAttributes.addFlashAttribute("warning", late)
        } catch (ValidationException | IllegalArgumentException e) {
            redirectAttributes.addFlashAttribute("error", e.message)
            return "redirect:/credit-debit-notes/new?type=${noteType}"
        }
        return "redirect:/credit-debit-notes?type=${noteType.toUpperCase()}"
    }
}
