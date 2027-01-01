package com.trading.app.controller

import com.trading.app.entity.DocumentKind
import com.trading.app.service.DocumentService
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Controller
import org.springframework.web.bind.annotation.*
import org.springframework.web.multipart.MultipartFile
import org.springframework.web.servlet.mvc.support.RedirectAttributes

@Controller
@RequestMapping("/documents")
class DocumentController {

    private static final Logger log = LoggerFactory.getLogger(DocumentController.class)

    private final DocumentService documentService

    DocumentController(DocumentService documentService) {
        this.documentService = documentService
    }

    @PostMapping("/upload")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_EDITOR')")
    String uploadDocument(
            @RequestParam("file") MultipartFile file,
            @RequestParam(name = "partyId", required = false) Long partyId,
            @RequestParam(name = "transactionId", required = false) Long transactionId,
            @RequestParam(name = "notes", required = false) String notes,
            @RequestParam(name = "kind", required = false) String kindStr,
            @RequestParam(name = "category", required = false) String category,
            RedirectAttributes redirectAttributes) {

        DocumentKind kind = DocumentKind.SUPPORTING
        if (kindStr?.trim()) {
            try { kind = DocumentKind.valueOf(kindStr.trim().toUpperCase()) }
            catch (IllegalArgumentException ignored) { kind = DocumentKind.SUPPORTING }
        }

        try {
            documentService.uploadDocument(file, partyId, transactionId, notes, kind, category)
            def label = (kind == DocumentKind.PRIMARY_BILL) ? "Bill" : "Document"
            redirectAttributes.addFlashAttribute("success", "${label} uploaded successfully")
        } catch (Exception e) {
            log.warn("Document upload failed: {}", e.message)
            redirectAttributes.addFlashAttribute("error", "Upload failed. Please check the file and try again.")
        }

        if (partyId) {
            return "redirect:/parties/${partyId}"
        } else if (transactionId) {
            return "redirect:/transactions/${transactionId}/edit"
        } else {
            return "redirect:/transactions"
        }
    }

    @GetMapping("/{id}/download")
    ResponseEntity<byte[]> downloadDocument(@PathVariable("id") Long id) {
        def doc = documentService.findById(id)
        if (!doc) return ResponseEntity.notFound().build()
        try {
            byte[] fileData = documentService.downloadDocument(id)
            def mime = doc.mimeType ?: "application/octet-stream"
            return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(mime))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"${doc.fileName ?: 'document'}\"")
                .body(fileData)
        } catch (RuntimeException e) {
            log.error("Error downloading document {}: {}", id, e.message)
            return ResponseEntity.notFound().build()
        }
    }

    /** Inline-view: used by the View Invoice button when a primary bill is attached. */
    @GetMapping("/{id}/view")
    ResponseEntity<byte[]> viewDocument(@PathVariable("id") Long id) {
        def doc = documentService.findById(id)
        if (!doc) return ResponseEntity.notFound().build()
        try {
            byte[] fileData = documentService.downloadDocument(id)
            def mime = doc.mimeType ?: "application/octet-stream"
            return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(mime))
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"${doc.fileName ?: 'document'}\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-cache, no-store, must-revalidate")
                .body(fileData)
        } catch (RuntimeException e) {
            log.error("Error viewing document {}: {}", id, e.message)
            return ResponseEntity.notFound().build()
        }
    }

    @PostMapping("/{id}/delete")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_ADMIN')")
    String deleteDocument(@PathVariable("id") Long id,
                          @RequestParam(name = "transactionId", required = false) Long transactionId,
                          @RequestParam(name = "partyId", required = false) Long partyId,
                          RedirectAttributes redirectAttributes) {
        try {
            documentService.deleteDocument(id)
            redirectAttributes.addFlashAttribute("success", "Document deleted successfully")
        } catch (Exception e) {
            log.warn("Document delete failed: {}", e.message)
            redirectAttributes.addFlashAttribute("error", "Could not delete the document. Please try again.")
        }
        if (transactionId) {
            return "redirect:/transactions/${transactionId}/edit"
        } else if (partyId) {
            return "redirect:/parties/${partyId}"
        }
        return "redirect:/transactions"
    }
}
