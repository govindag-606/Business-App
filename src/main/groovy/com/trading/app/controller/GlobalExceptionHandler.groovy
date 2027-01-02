package com.trading.app.controller

import com.trading.app.exception.DomainException
import com.trading.app.exception.RestoreFailedException
import org.apache.catalina.connector.ClientAbortException
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.Logger
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.orm.ObjectOptimisticLockingFailureException
import org.springframework.security.access.AccessDeniedException
import org.springframework.web.HttpRequestMethodNotSupportedException
import org.springframework.web.bind.annotation.ControllerAdvice
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import org.springframework.web.multipart.MaxUploadSizeExceededException
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.servlet.NoHandlerFoundException
import org.springframework.web.servlet.mvc.support.RedirectAttributes

import java.sql.SQLException

// One place that turns every uncaught exception into a user-facing outcome, so new pages and
// controllers are covered without adding their own try/catch.
//
// Two dispositions:
//   * Recoverable (the user can fix their input): friendly message flashed as "error" and a
//     redirect back to the page they came from (post-redirect-get). The message is rendered once,
//     globally, by layout.html. Submitted form values are not preserved — the reason is shown and
//     the user re-enters. When there is no safe page to go back to, the error view is rendered
//     instead of redirecting, so a failing GET can never loop.
//   * Unexpected (a bug): the error view with a reference id; the raw cause is logged, never shown.
//
// Database and framework messages are never surfaced verbatim — they can leak SQL, table and
// column names. Integrity violations are mapped to a category message by SQLState.
@ControllerAdvice
class GlobalExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler)

    // Business-rule failures (ValidationException / InvalidTransactionException / InvalidPartyException)
    // already carry a message written for the user.
    @ExceptionHandler(DomainException)
    Object handleDomain(DomainException ex, HttpServletRequest req, RedirectAttributes flash) {
        log.warn("Domain error on {}: {}", req.requestURI, ex.message)
        return recover(req, flash, ex.message ?: "That action could not be completed. Please review your input.")
    }

    // Business rules across the app raise these with a message written for the user
    // (e.g. "Cannot transfer to the same account", "Financial year is already closed").
    @ExceptionHandler([IllegalArgumentException, IllegalStateException])
    Object handleIllegal(RuntimeException ex, HttpServletRequest req, RedirectAttributes flash) {
        log.warn("Rejected on {}: {}", req.requestURI, ex.message)
        return recover(req, flash, ex.message ?: "That action could not be completed. Please review your input.")
    }

    // A path or query value of the wrong type, e.g. /accounts/abc/edit.
    @ExceptionHandler(MethodArgumentTypeMismatchException)
    Object handleTypeMismatch(MethodArgumentTypeMismatchException ex, HttpServletRequest req, RedirectAttributes flash) {
        log.warn("Bad parameter on {}: {}", req.requestURI, ex.message)
        return recover(req, flash, "That link or value was not valid. Please try again.")
    }

    // Upload past the configured limit (see spring.servlet.multipart.max-file-size).
    @ExceptionHandler(MaxUploadSizeExceededException)
    Object handleUploadSize(MaxUploadSizeExceededException ex, HttpServletRequest req, RedirectAttributes flash) {
        log.warn("Upload too large on {}", req.requestURI)
        return recover(req, flash, "The file is too large. Please upload a smaller file (2000 MB maximum).")
    }

    // Two edits to the same row collided; the @Version column caught it.
    @ExceptionHandler(ObjectOptimisticLockingFailureException)
    Object handleOptimisticLock(ObjectOptimisticLockingFailureException ex, HttpServletRequest req, RedirectAttributes flash) {
        log.warn("Concurrent edit on {}: {}", req.requestURI, ex.message)
        return recover(req, flash,
            "Someone else changed this record while you had it open. Please reopen it and apply your change again.")
    }

    // A database constraint was hit (unique / foreign key / not-null / check). Mapped by SQLState so
    // no SQL, table or column name reaches the user.
    @ExceptionHandler(DataIntegrityViolationException)
    Object handleIntegrity(DataIntegrityViolationException ex, HttpServletRequest req, RedirectAttributes flash) {
        log.warn("Data integrity violation on {}: {}", req.requestURI, ex.mostSpecificCause?.message)
        return recover(req, flash, integrityMessage(ex))
    }

    // An action endpoint (POST-only) opened with the wrong method, e.g. a GET to a stale link.
    @ExceptionHandler(HttpRequestMethodNotSupportedException)
    Object handleMethodNotSupported(HttpRequestMethodNotSupportedException ex, HttpServletRequest req, RedirectAttributes flash) {
        log.warn("Method not supported on {}: {}", req.requestURI, ex.message)
        return recover(req, flash, "That action cannot be opened directly. Please use the button or link that performs it.")
    }

    // The signed-in user's role or capabilities do not cover this action (@PreAuthorize).
    @ExceptionHandler(AccessDeniedException)
    Object handleAccessDenied(AccessDeniedException ex, HttpServletRequest req, RedirectAttributes flash) {
        log.warn("Access denied on {}", req.requestURI)
        return recover(req, flash, "You do not have permission to do this. Ask the firm's owner to give you access.", HttpStatus.FORBIDDEN)
    }

    // A request with no matching handler. Real mistyped addresses get a proper "Page not found" page;
    // the usual probes (/favicon.ico and the like) get it too, harmlessly — their body is ignored.
    @ExceptionHandler(NoHandlerFoundException)
    ModelAndView handleNotFound(NoHandlerFoundException ex, HttpServletRequest req) {
        return errorView(HttpStatus.NOT_FOUND, "That page was not found. Check the address, or use the menu.", req, null)
    }

    // The client (browser) went away while we were still sending the response — a download cancelled,
    // a tab closed. The connection is gone, so nothing can be written back and no error page can be
    // rendered; log it quietly instead of as a bug.
    @ExceptionHandler(ClientAbortException)
    void handleClientAbort(ClientAbortException ex, HttpServletRequest req) {
        log.debug("Client disconnected on {}", req.requestURI)
    }

    // Plain text: a redirect or a page with the layout would read the broken database and lose the message.
    @ExceptionHandler(RestoreFailedException)
    ResponseEntity<String> handleRestoreFailed(RestoreFailedException ex) {
        return ResponseEntity.internalServerError().contentType(new MediaType("text", "plain", java.nio.charset.StandardCharsets.UTF_8)).body(ex.message)
    }

    // Anything not matched above is treated as a bug: show the error page with a reference id and
    // log the full cause. Never redirect — the failing page may be a GET, which would loop.
    @ExceptionHandler(Exception)
    ModelAndView handleUnexpected(Exception ex, HttpServletRequest req, HttpServletResponse res) {
        // The response was already partly sent (e.g. a file stream that failed midway, or a client
        // that dropped as we wrote). An error page cannot be rendered over it — trying would throw a
        // second time. Log once and stop.
        if (res.committed) {
            log.warn("Error after the response had started on {}: {}", req.requestURI, ex.toString())
            return null
        }
        String ref = UUID.randomUUID().toString().substring(0, 8).toUpperCase()
        log.error("Unexpected error [ref=${ref}] on ${req.requestURI}:", ex)
        return errorView(HttpStatus.INTERNAL_SERVER_ERROR,
            "Something went wrong on our side. Please try again or report this.", req, ref)
    }

    // ---- helpers ----

    // Flash the message and send the user back where they came from so the layout renders it once.
    // Falls back to the error view when returning would loop (no Referer, or Referer is this same
    // URL — typical for a GET that failed while rendering).
    private Object recover(HttpServletRequest req, RedirectAttributes flash, String message, HttpStatus status = HttpStatus.BAD_REQUEST) {
        String referer = req.getHeader("Referer")
        String current = req.requestURL?.toString()
        if (referer && referer != current) {
            flash.addFlashAttribute("error", message)
            return "redirect:${referer}"
        }
        return errorView(status, message, req, null)
    }

    private static ModelAndView errorView(HttpStatus status, String message, HttpServletRequest req, String ref) {
        def mav = new ModelAndView("error")
        mav.status = status
        mav.addObject("status", status.value())
        mav.addObject("error", message)
        mav.addObject("path", req.requestURI)
        if (ref != null) mav.addObject("errorRef", ref)
        // Tells layout.html not to also show this as a top-of-page alert (the error card shows it).
        mav.addObject("suppressLayoutAlert", true)
        return mav
    }

    // Each known database constraint mapped to a message that names the real thing. Keyed by the
    // constraint/index name as it appears in the driver's message (matched case-insensitively as a
    // substring, so H2's "..._INDEX_E" suffixes still match). Legacy names from before the firm_id
    // rename are kept as aliases. Add a line here when a new constraint is introduced; anything not
    // listed falls back to the SQLState category message below.
    private static final Map<String, String> CONSTRAINT_MESSAGES = [
        "uk_account_firm_number"    : "That account number is already used by another account. Enter a different one.",
        "uk_account_owner_number"   : "That account number is already used by another account. Enter a different one.",
        "ux_account_owner_party"    : "An account for this party already exists.",
        "uk_party_firm_name"        : "A party with this name already exists. Use a different name.",
        "uk_party_owner_name"       : "A party with this name already exists. Use a different name.",
        "uk_product_firm_name_unit" : "A product with this name and unit already exists. Use a different name or unit.",
        "uk_product_key"            : "A product with this name and unit already exists. Use a different name or unit.",
        "uk_app_user_username"      : "That username is already taken. Choose a different one.",
        "uk_cdn_tenant_number"      : "A credit/debit note with this number already exists.",
        "uk_invoice_counter_firm_fy": "The invoice number is already in use. Reload the page and try again.",
        "uk_invoice_counter_tenant_fy": "The invoice number is already in use. Reload the page and try again.",
        "uk_inventory_firm_product" : "Stock for this product already exists.",
        "uk_inventory_tenant_product": "Stock for this product already exists.",
        "uk_user_capability"        : "That capability is already granted to this user.",
        "uk_firm_settings_firm"     : "Settings for this firm already exist.",
        "uk_firm_settings_owner"    : "Settings for this firm already exist.",
    ].asImmutable()

    private static String integrityMessage(DataIntegrityViolationException ex) {
        String cause = ex.mostSpecificCause?.message?.toLowerCase() ?: ""
        Map.Entry<String, String> hit = CONSTRAINT_MESSAGES.find { cause.contains(it.key) }
        if (hit) return hit.value
        switch (sqlState(ex)) {
            case "23505": return "This could not be saved because a value that must be unique is already in use. Please check for an existing entry."
            case "23503": return "This could not be done because the record is linked to other data. Update or remove the related records first."
            case "23502": return "A required value is missing. Please fill in all required fields."
            case "23514": return "A value is outside the allowed range. Please review your input."
            default:      return "This could not be saved because it breaks a data rule. Please review your input and try again."
        }
    }

    private static String sqlState(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (t instanceof SQLException) return ((SQLException) t).getSQLState()
            if (t.getCause() == t) break
        }
        return null
    }
}
