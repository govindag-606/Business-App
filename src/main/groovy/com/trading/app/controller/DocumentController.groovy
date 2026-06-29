package com.trading.app.controller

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
    String uploadDocument(
            @RequestParam("file") MultipartFile file,
            @RequestParam(name = "partyId", required = false) Long partyId,
            @RequestParam(name = "transactionId", required = false) Long transactionId,
            @RequestParam(name = "notes", required = false) String notes,
            RedirectAttributes redirectAttributes) {

        try {
            documentService.uploadDocument(file, partyId, transactionId, notes)
            redirectAttributes.addFlashAttribute("success", "Document uploaded successfully")

            if (partyId) {
                return "redirect:/parties/${partyId}"
            } else if (transactionId) {
                return "redirect:/transactions/${transactionId}/edit"
            } else {
                return "redirect:/transactions"
            }
        } catch (RuntimeException e) {
            log.error("Error uploading document: {}", e.message)
            redirectAttributes.addFlashAttribute("error", "Upload failed: ${e.message}")

            if (partyId) {
                return "redirect:/parties/${partyId}"
            } else if (transactionId) {
                return "redirect:/transactions/${transactionId}/edit"
            } else {
                return "redirect:/transactions"
            }
        } catch (Exception e) {
            log.error("Unexpected error uploading document: ", e)
            redirectAttributes.addFlashAttribute("error", "An unexpected error occurred")

            if (partyId) {
                return "redirect:/parties/${partyId}"
            } else if (transactionId) {
                return "redirect:/transactions/${transactionId}/edit"
            } else {
                return "redirect:/transactions"
            }
        }
    }

    @GetMapping("/{id}/download")
    ResponseEntity<byte[]> downloadDocument(@PathVariable("id") Long id) {
        try {
            def doc = documentService.getDocumentsForParty(null)  // Will fetch from DB via service
            byte[] fileData = documentService.downloadDocument(id)

            return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/octet-stream"))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"${doc?.fileName ?: 'document'}\"")
                .body(fileData)
        } catch (RuntimeException e) {
            log.error("Error downloading document {}: {}", id, e.message)
            return ResponseEntity.notFound().build()
        }
    }

    @PostMapping("/{id}/delete")
    String deleteDocument(@PathVariable("id") Long id, RedirectAttributes redirectAttributes) {
        try {
            documentService.deleteDocument(id)
            redirectAttributes.addFlashAttribute("success", "Document deleted successfully")
        } catch (RuntimeException e) {
            log.error("Error deleting document {}: {}", id, e.message)
            redirectAttributes.addFlashAttribute("error", "Delete failed: ${e.message}")
        }
        return "redirect:/transactions"
    }
}
