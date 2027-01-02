package com.trading.app.controller

import com.trading.app.exception.ValidationException
import com.trading.app.entity.BackupFrequency
import com.trading.app.repository.FirmRepository
import com.trading.app.repository.UserRepository
import com.trading.app.service.BackupSchedulerService
import com.trading.app.service.DataPortabilityService
import com.trading.app.service.FirmSettingsService
import com.trading.app.service.JournalReconciliationService
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.core.io.Resource
import org.springframework.http.HttpHeaders
import org.springframework.http.ResponseEntity
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.*
import org.springframework.web.multipart.MultipartFile
import org.springframework.web.servlet.mvc.support.RedirectAttributes

@Controller
@RequestMapping("/admin")
class AdminController {

    private static final Logger log = LoggerFactory.getLogger(AdminController.class)

    private final FirmSettingsService firmSettingsService
    private final DataPortabilityService dataPortabilityService
    private final BackupSchedulerService backupSchedulerService
    private final JournalReconciliationService journalReconciliationService

    private final UserRepository userRepository
    private final FirmRepository firmRepository
    @org.springframework.beans.factory.annotation.Autowired com.trading.app.config.StartupSeed startupSeed

    AdminController(FirmSettingsService firmSettingsService, DataPortabilityService dataPortabilityService, BackupSchedulerService backupSchedulerService, JournalReconciliationService journalReconciliationService, UserRepository userRepository, FirmRepository firmRepository) {
        this.userRepository = userRepository
        this.firmRepository = firmRepository
        this.firmSettingsService = firmSettingsService
        this.dataPortabilityService = dataPortabilityService
        this.backupSchedulerService = backupSchedulerService
        this.journalReconciliationService = journalReconciliationService
    }

    @GetMapping("/accounting/reconciliation")
    String reconciliation(Model model) {
        model.addAttribute("rows", journalReconciliationService.report())
        model.addAttribute("firmNames", firmRepository.findAll().collectEntries { [(it.id): it.name] })
        return "journal-reconciliation"
    }

    @GetMapping("/data")
    String dataAdmin(Model model) {
        model.addAttribute("settings", firmSettingsService.getSettings())
        // copies: the listed maps are cached by the scheduler service
        model.addAttribute("autoBackups", backupSchedulerService.listAutoBackups()
            .collect { it + [size: formatSize(it.sizeBytes as long)] })
        model.addAttribute("missingFiles", dataPortabilityService.missingFiles(null))
        return "data-admin"
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024) return "${bytes} B"
        List<String> units = ["KB", "MB", "GB"]
        double value = bytes / 1024d
        int i = 0
        while (value >= 1024 && i < units.size() - 1) {
            value /= 1024
            i++
        }
        return String.format(Locale.ROOT, "%.1f %s", value, units[i])
    }

    @GetMapping("/backup-file")
    @ResponseBody
    ResponseEntity<byte[]> downloadAutoBackup(@RequestParam("name") String name,
                                              @RequestParam(name = "folder", required = false) String folder) {
        try {
            File f = backupSchedulerService.resolveAutoBackup(name, folder)
            if (f == null) return ResponseEntity.notFound().build()
            HttpHeaders headers = new HttpHeaders()
            headers.set("Content-Disposition", "attachment; filename=\"${f.name}\"")
            headers.set("Content-Type", "application/zip")
            return ResponseEntity.ok().headers(headers).body(f.bytes)
        } catch (Exception e) {
            log.error("Auto-backup download failed for {}: {}", name, e.message)
            return ResponseEntity.internalServerError().body("Download failed. Please try again.".bytes)
        }
    }

    @PostMapping("/backup-file/delete")
    String deleteAutoBackup(@RequestParam("name") String name,
                            @RequestParam(name = "folder", required = false) String folder, RedirectAttributes ra) {
        File f = backupSchedulerService.resolveAutoBackup(name, folder)
        if (f == null) {
            ra.addFlashAttribute("error", "Backup file not found or invalid name.")
        } else if (f.delete()) {
            backupSchedulerService.invalidateBackupCache()
            ra.addFlashAttribute("success", "Deleted ${f.name}.")
        } else {
            ra.addFlashAttribute("error", "Could not delete ${f.name} (filesystem refused).")
        }
        return "redirect:/admin/data"
    }

    @PostMapping("/backup-now")
    String backupNow(RedirectAttributes ra) {
        List<Long> leftOut = []
        File out = backupSchedulerService.runNow(leftOut)
        backupSchedulerService.invalidateBackupCache()
        ra.addFlashAttribute("success", "Backup written: ${out.absolutePath} (${out.length()} bytes).")
        if (leftOut) ra.addFlashAttribute("warning", "Attached files that could not be read, so they are not in this backup: ${leftOut.size()} (document ${leftOut.take(5).join(', ')}). Older backups were kept. Close the program that uses the file and back up again.")
        return "redirect:/admin/data"
    }

    @PostMapping("/schedule")
    String saveSchedule(@RequestParam("backupFrequency") String backupFrequency,
                        @RequestParam(name = "backupRetentionCount", required = false, defaultValue = "7") Integer backupRetentionCount,
                        @RequestParam(name = "backupDirectory", required = false, defaultValue = "./backups") String backupDirectory,
                        RedirectAttributes ra) {
        def s = firmSettingsService.getSettings()
        s.backupFrequency      = BackupFrequency.valueOf(backupFrequency)
        s.backupRetentionCount = Math.max(0, backupRetentionCount ?: 0)
        s.backupDirectory      = (backupDirectory?.trim()) ?: "./backups"
        firmSettingsService.saveSettings(s)
        ra.addFlashAttribute("success", "Backup schedule updated.")
        return "redirect:/admin/data"
    }

    @GetMapping("/backup/csv")
    @ResponseBody
    ResponseEntity<Resource> downloadCsvBundle() {
        File zip
        try {
            zip = dataPortabilityService.exportCsvBundleFile()
        } catch (ValidationException | IllegalStateException e) {
            throw e     // its message is for the user
        } catch (Exception e) {
            log.error("Portable CSV export failed: ", e)
            return ResponseEntity.internalServerError().build()
        }
        String ts = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date())
        HttpHeaders headers = new HttpHeaders()
        headers.set("Content-Disposition", "attachment; filename=\"trading-portable-${ts}.zip\"")
        headers.set("Content-Type", "application/zip")
        return ResponseEntity.ok().headers(headers).contentLength(zip.length()).body(BackupController.streamingZip(zip))
    }

    @GetMapping("/backup")
    @ResponseBody
    ResponseEntity<byte[]> downloadBackup() {
        try {
            byte[] sql = dataPortabilityService.exportSql()
            String ts = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date())
            String filename = "trading-backup-${ts}.sql"
            HttpHeaders headers = new HttpHeaders()
            headers.set("Content-Disposition", "attachment; filename=\"${filename}\"")
            headers.set("Content-Type", "application/sql")
            return ResponseEntity.ok().headers(headers).body(sql)
        } catch (Exception e) {
            log.error("Backup export failed: ", e)
            return ResponseEntity.internalServerError().body("Backup failed. Please try again.".bytes)
        }
    }

    @GetMapping("/backup/compressed")
    @ResponseBody
    ResponseEntity<byte[]> downloadBackupCompressed() {
        try {
            byte[] compressed = dataPortabilityService.exportSqlCompressed()
            String ts = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date())
            String filename = "trading-backup-${ts}.sql.gz"
            HttpHeaders headers = new HttpHeaders()
            headers.set("Content-Disposition", "attachment; filename=\"${filename}\"")
            headers.set("Content-Type", "application/gzip")
            return ResponseEntity.ok().headers(headers).body(compressed)
        } catch (Exception e) {
            log.error("Compressed backup export failed: ", e)
            return ResponseEntity.internalServerError().body("Backup failed. Please try again.".bytes)
        }
    }

    @PostMapping("/restore/validate")
    @ResponseBody
    String validateRestoreFile(@RequestParam("file") MultipartFile file) {
        try {
            if (file == null || file.empty) return "error: No file selected."
            if (file.originalFilename?.endsWith(".zip")) {
                dataPortabilityService.validateCsvBundle(file.bytes)
            } else {
                dataPortabilityService.validateSqlScript(file.bytes)
            }
            return "ok: ${file.originalFilename} appears valid."
        } catch (com.trading.app.exception.ValidationException e) {
            return "error: ${e.message}"
        } catch (Exception e) {
            log.error("Restore-file validation failed", e)
            return "error: Could not read this file. Please check it is a valid backup."
        }
    }

    @PostMapping("/restore/csv")
    String restoreCsvBackup(@RequestParam("file") MultipartFile file, RedirectAttributes ra, HttpServletRequest request, HttpServletResponse response) {
        if (file == null || file.empty) throw new ValidationException("No file selected.")
        if (!file.originalFilename?.endsWith(".zip")) throw new ValidationException("File must be a .zip bundle")
        int missing = dataPortabilityService.importCsvBundle(file.bytes)
        startupSeed.fillEmptyStockValues()
        // The logins came back with the data. On another computer the admin's password is now the one from the backup.
        new SecurityContextLogoutHandler().logout(request, response, null)
        ra.addFlashAttribute("success", "Database restored from ${file.originalFilename}. Sign in with the username and password from that backup.")
        if (missing) ra.addFlashAttribute("warning", DataPortabilityService.missingFilesMessage(missing))
        return "redirect:/login"
    }
}
