package com.trading.app.controller

import com.trading.app.exception.RestoreFailedException
import com.trading.app.repository.FirmRepository
import com.trading.app.repository.UserRepository
import com.trading.app.service.DataPortabilityService
import com.trading.app.service.FirmSettingsService
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.core.io.AbstractResource
import org.springframework.core.io.Resource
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
    private final FirmRepository firmRepository
    private final FirmSettingsService firmSettingsService
    @org.springframework.beans.factory.annotation.Autowired com.trading.app.config.StartupSeed startupSeed

    BackupController(DataPortabilityService dataPortability, UserRepository userRepository,
                     FirmRepository firmRepository, FirmSettingsService firmSettingsService) {
        this.dataPortability = dataPortability
        this.userRepository = userRepository
        this.firmRepository = firmRepository
        this.firmSettingsService = firmSettingsService
    }

    // ---- Firm user: download own data ----

    @GetMapping("/backup")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_ADMIN')")
    String firmBackupPage(Model model) {
        model.addAttribute("firmSettings", firmSettingsService.getSettings())
        def me = currentFirmUser()
        if (me?.firmId) model.addAttribute("missingFiles", dataPortability.missingFiles(me.firmId))
        return "backup"
    }

    @GetMapping("/backup/download")
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('FIRM_ADMIN')")
    ResponseEntity<Resource> firmDownload() {
        def me = currentFirmUser()
        if (me == null || me.firmId == null) return ResponseEntity.status(403).build()
        File zip = dataPortability.exportFirmCsvBundleFile(me.firmId)
        return zipResponse(zip, "trading-backup-${sanitize(me.username)}-${LocalDate.now()}.zip")
    }

    // ---- Admin: per-firm backup + import ----
    // Path id is a firm id now — admin picks a firm directly from the /admin/firms list.

    @GetMapping("/admin/firms/{firmId}/backup")
    ResponseEntity<Resource> adminFirmDownload(@PathVariable Long firmId) {
        def firm = firmRepository.findById(firmId).orElse(null)
        if (firm == null) return ResponseEntity.notFound().build()
        File zip = dataPortability.exportFirmCsvBundleFile(firmId)
        return zipResponse(zip, "trading-backup-${sanitize(firm.name)}-${LocalDate.now()}.zip")
    }

    @PostMapping("/admin/firms/{firmId}/import")
    String adminFirmImport(@PathVariable Long firmId,
                           @RequestParam("file") MultipartFile file,
                           RedirectAttributes redirectAttributes) {
        def firm = firmRepository.findById(firmId).orElse(null)
        if (firm == null) {
            redirectAttributes.addFlashAttribute("error", "Firm not found.")
            return "redirect:/admin/firms"
        }
        if (file == null || file.isEmpty()) {
            redirectAttributes.addFlashAttribute("error", "No file uploaded.")
            return "redirect:/admin/firms"
        }
        try {
            def admin = userRepository.findByUsername(SecurityContextHolder.context.authentication?.name).orElse(null)
            int missing = dataPortability.importFirmCsvBundle(file.getBytes(), firmId, admin?.id)
            startupSeed.fillEmptyStockValues()
            redirectAttributes.addFlashAttribute("success",
                "Imported backup into firm '${firm.name}'. Existing rows for that firm were replaced.")
            if (missing) redirectAttributes.addFlashAttribute("warning", DataPortabilityService.missingFilesMessage(missing))
        } catch (RestoreFailedException e) {
            throw e
        } catch (IllegalStateException e) {
            redirectAttributes.addFlashAttribute("error", e.message)
        } catch (Exception e) {
            log.warn("Firm import failed for firm {}: {}", firmId, e.message)
            redirectAttributes.addFlashAttribute("error", "Import failed. Please ensure the file is a valid backup bundle for this firm.")
        }
        return "redirect:/admin/firms"
    }

    // ---- helpers ----

    private com.trading.app.entity.User currentFirmUser() {
        def auth = SecurityContextHolder.getContext().getAuthentication()
        if (auth == null || !auth.isAuthenticated()) return null
        def user = userRepository.findByUsername(auth.getName()).orElse(null)
        if (user == null || !com.trading.app.security.Roles.isFirmRole(user.role)) return null
        return user
    }


    private ResponseEntity<Resource> zipResponse(File zip, String filename) {
        HttpHeaders headers = new HttpHeaders()
        headers.setContentDisposition(org.springframework.http.ContentDisposition.attachment().filename(filename).build())
        return ResponseEntity.ok()
            .headers(headers)
            .contentType(MediaType.parseMediaType("application/zip"))
            .contentLength(zip.length())
            .body(streamingZip(zip))
    }

    // Streams the temp bundle straight from disk (never the whole ZIP in RAM) and deletes it once the
    // response has been read. The stream is opened lazily inside getInputStream() — only when the converter
    // actually reads the body — so a request that never reads it (e.g. HEAD) leaves no open handle behind.
    // contentLength() is overridden so the converter does not drain the stream to size it.
    static Resource streamingZip(File zip) {
        return new AbstractResource() {
            @Override String getDescription() { return "bank backup ${zip.name}" }
            @Override boolean exists() { return zip.exists() }
            @Override long contentLength() { return zip.length() }
            @Override String getFilename() { return zip.name }
            @Override InputStream getInputStream() throws IOException {
                return new FileInputStream(zip) {
                    @Override void close() throws IOException {
                        try { super.close() } finally { zip.delete() }
                    }
                }
            }
        }
    }

    private static String sanitize(String s) {
        return s == null ? "unknown" : s.replaceAll(/[^a-zA-Z0-9_-]/, "_")
    }
}
