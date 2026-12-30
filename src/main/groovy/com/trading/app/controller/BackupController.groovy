package com.trading.app.controller

import com.trading.app.repository.UserRepository
import com.trading.app.service.DataPortabilityService
import com.trading.app.service.FirmSettingsService
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.core.io.ByteArrayResource
import org.springframework.http.HttpHeaders
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.*
import org.springframework.web.multipart.MultipartFile
import org.springframework.web.servlet.mvc.support.RedirectAttributes

import java.time.LocalDate

@Controller
class BackupController {

    private static final Logger log = LoggerFactory.getLogger(BackupController.class)

    private final DataPortabilityService dataPortability
    private final UserRepository userRepository
    private final FirmSettingsService firmSettingsService

    BackupController(DataPortabilityService dataPortability, UserRepository userRepository,
                     FirmSettingsService firmSettingsService) {
        this.dataPortability = dataPortability
        this.userRepository = userRepository
        this.firmSettingsService = firmSettingsService
    }

    // ---- Firm user: download own data ----

    @GetMapping("/backup")
    String firmBackupPage(Model model) {
        model.addAttribute("firmSettings", firmSettingsService.getSettings())
        return "backup"
    }

    @GetMapping("/backup/download")
    ResponseEntity<ByteArrayResource> firmDownload() {
        def me = currentFirmUser()
        if (me == null) return ResponseEntity.status(403).build()
        byte[] zip = dataPortability.exportFirmCsvBundle(me.id)
        return zipResponse(zip, "trading-backup-${sanitize(me.username)}-${LocalDate.now()}.zip")
    }

    // ---- Admin: per-firm backup + import ----

    @GetMapping("/admin/users/{id}/backup")
    ResponseEntity<ByteArrayResource> adminFirmDownload(@PathVariable Long id) {
        def user = userRepository.findById(id).orElse(null)
        if (user == null || user.role != "FIRM") return ResponseEntity.notFound().build()
        byte[] zip = dataPortability.exportFirmCsvBundle(user.id)
        return zipResponse(zip, "trading-backup-${sanitize(user.username)}-${LocalDate.now()}.zip")
    }

    @PostMapping("/admin/users/{id}/import")
    String adminFirmImport(@PathVariable Long id,
                           @RequestParam("file") MultipartFile file,
                           RedirectAttributes redirectAttributes) {
        def user = userRepository.findById(id).orElse(null)
        if (user == null || user.role != "FIRM") {
            redirectAttributes.addFlashAttribute("error", "Firm user not found.")
            return "redirect:/admin/users"
        }
        if (file == null || file.isEmpty()) {
            redirectAttributes.addFlashAttribute("error", "No file uploaded.")
            return "redirect:/admin/users"
        }
        try {
            dataPortability.importFirmCsvBundle(file.getBytes(), user.id)
            redirectAttributes.addFlashAttribute("success",
                "Imported backup into firm '${user.username}'. Existing rows for that firm were replaced.")
        } catch (Exception e) {
            log.warn("Firm import failed for user {}: {}", user.username, e.message)
            redirectAttributes.addFlashAttribute("error", "Import failed: ${e.message}")
        }
        return "redirect:/admin/users"
    }

    // ---- helpers ----

    private com.trading.app.entity.User currentFirmUser() {
        def auth = SecurityContextHolder.getContext().getAuthentication()
        if (auth == null || !auth.isAuthenticated()) return null
        def user = userRepository.findByUsername(auth.getName()).orElse(null)
        if (user == null || user.role != "FIRM") return null
        return user
    }

    private ResponseEntity<ByteArrayResource> zipResponse(byte[] bytes, String filename) {
        HttpHeaders headers = new HttpHeaders()
        headers.setContentDisposition(org.springframework.http.ContentDisposition.attachment().filename(filename).build())
        return ResponseEntity.ok()
            .headers(headers)
            .contentType(MediaType.parseMediaType("application/zip"))
            .contentLength(bytes.length)
            .body(new ByteArrayResource(bytes))
    }

    private static String sanitize(String s) {
        return s == null ? "unknown" : s.replaceAll(/[^a-zA-Z0-9_-]/, "_")
    }
}
