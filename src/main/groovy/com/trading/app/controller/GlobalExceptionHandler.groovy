package com.trading.app.controller

import com.trading.app.exception.ValidationException
import com.trading.app.exception.InvalidTransactionException
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.ControllerAdvice
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.ResponseStatus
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

    @ExceptionHandler(Exception)
    String handleGenericException(Exception ex, RedirectAttributes redirectAttributes, WebRequest request) {
        log.error("Unexpected error: ", ex)
        Throwable cause = ex.cause
        while (cause != null) {
            log.error("Caused by: {} - {}", cause.class.simpleName, cause.message)
            cause = cause.cause
        }
        String errorMsg = ex.cause?.message ?: ex.message ?: "An unexpected error occurred"
        redirectAttributes.addFlashAttribute("error", errorMsg)
        return getRedirectPath(request)
    }

    private String getRedirectPath(WebRequest request) {
        String referrer = request.getHeader("Referer")
        // Redirect to source page if Referer exists, else home
        return referrer ? "redirect:${referrer}" : "redirect:/"
    }
}
