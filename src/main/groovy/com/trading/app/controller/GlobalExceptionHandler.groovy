package com.trading.app.controller

import com.trading.app.exception.ValidationException
import com.trading.app.exception.InvalidTransactionException
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.ControllerAdvice
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.servlet.NoHandlerFoundException
import org.springframework.web.servlet.mvc.support.RedirectAttributes
import org.springframework.web.context.request.WebRequest
import org.slf4j.Logger
import org.slf4j.LoggerFactory

@ControllerAdvice
class GlobalExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler)

    @ExceptionHandler(ValidationException)
    String handleValidationException(ValidationException ex, RedirectAttributes redirectAttributes, WebRequest request) {
        log.error("Validation error: {}", ex.message)
        redirectAttributes.addFlashAttribute("error", ex.message)
        return getRedirectPath(request)
    }

    @ExceptionHandler(InvalidTransactionException)
    String handleInvalidTransaction(InvalidTransactionException ex, RedirectAttributes redirectAttributes, WebRequest request) {
        log.warn("Invalid transaction operation: {}", ex.message)
        redirectAttributes.addFlashAttribute("error", "Transaction operation failed: ${ex.message}")
        return getRedirectPath(request)
    }

    // 404s for /favicon.ico and other missing routes are noise, not errors.
    @ExceptionHandler(NoHandlerFoundException)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    void handleNotFound(NoHandlerFoundException ex) {}

    // Admin (no tenant) hitting a tenant-scoped page — expected, not a server error.
    @ExceptionHandler(IllegalStateException)
    String handleIllegalState(IllegalStateException ex, RedirectAttributes redirectAttributes, WebRequest request) {
        log.warn("Illegal state: {}", ex.message)
        redirectAttributes.addFlashAttribute("error", ex.message)
        return getRedirectPath(request)
    }

    /**
     * Framework / unexpected exceptions (NullPointer, MissingMethod, SQL, …) render the error
     * view directly instead of flash-and-redirect. Reason: the crashing URL is often the page
     * the user came from, so redirecting back = infinite 500 loop. A short reference id is
     * shown to the user and included in logs so support can trace it.
     */
    @ExceptionHandler(Exception)
    ModelAndView handleGenericException(Exception ex, HttpServletRequest request) {
        String ref = UUID.randomUUID().toString().substring(0, 8).toUpperCase()
        log.error("Unexpected error [ref=${ref}] on ${request.requestURI}:", ex)
        def mav = new ModelAndView("error")
        mav.status = HttpStatus.INTERNAL_SERVER_ERROR
        mav.addObject("status", 500)
        mav.addObject("error", "Something went wrong on our side. Please try again or report this.")
        mav.addObject("errorRef", ref)
        mav.addObject("path", request.requestURI)
        return mav
    }

    private String getRedirectPath(WebRequest request) {
        String referrer = request.getHeader("Referer")
        // Redirect to source page if Referer exists, else home
        return referrer ? "redirect:${referrer}" : "redirect:/"
    }
}
