package com.trading.app.exception

import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.validation.FieldError
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.context.request.WebRequest
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.orm.ObjectOptimisticLockingFailureException
import java.time.LocalDateTime

/**
 * Global exception handler for the Trading App.
 * Provides consistent error responses across all endpoints.
 * Handles validation errors, business logic errors, concurrency issues, and database constraints.
 */
@RestControllerAdvice
class GlobalExceptionHandler {

    /**
     * Handle validation errors from @Valid annotations.
     * Collects all field-level validation failures and returns them in a structured format.
     */
    @ExceptionHandler(MethodArgumentNotValidException)
    ResponseEntity<ErrorResponse> handleValidationException(
            MethodArgumentNotValidException ex,
            WebRequest request) {

        Map<String, String> fieldErrors = [:]
        ex.bindingResult.allErrors.forEach { error ->
            String fieldName = (error instanceof FieldError) ? error.field : error.objectName
            String errorMessage = error.defaultMessage
            fieldErrors[fieldName] = errorMessage
        }

        ErrorResponse errorResponse = new ErrorResponse(
            timestamp: LocalDateTime.now(),
            status: HttpStatus.BAD_REQUEST.value(),
            error: "Validation Error",
            message: "Input validation failed. Please check the field errors.",
            path: request.getDescription(false).replace("uri=", ""),
            fieldErrors: fieldErrors
        )

        return new ResponseEntity<>(errorResponse, HttpStatus.BAD_REQUEST)
    }

    /**
     * Handle business logic errors (RuntimeException with descriptive messages).
     * These are intentional validation failures like insufficient stock, credit limit exceeded, etc.
     */
    @ExceptionHandler(RuntimeException)
    ResponseEntity<ErrorResponse> handleBusinessLogicException(
            RuntimeException ex,
            WebRequest request) {

        // Categorize the exception by message content
        String errorType = categorizeBusinessError(ex.message)
        HttpStatus status = getHttpStatusForBusinessError(errorType)

        ErrorResponse errorResponse = new ErrorResponse(
            timestamp: LocalDateTime.now(),
            status: status.value(),
            error: errorType,
            message: ex.message ?: "An error occurred",
            path: request.getDescription(false).replace("uri=", "")
        )

        return new ResponseEntity<>(errorResponse, status)
    }

    /**
     * Handle optimistic locking failures (concurrent modifications).
     * Indicates that the data was modified by another transaction.
     */
    @ExceptionHandler(ObjectOptimisticLockingFailureException)
    ResponseEntity<ErrorResponse> handleOptimisticLockingException(
            ObjectOptimisticLockingFailureException ex,
            WebRequest request) {

        ErrorResponse errorResponse = new ErrorResponse(
            timestamp: LocalDateTime.now(),
            status: HttpStatus.CONFLICT.value(),
            error: "Concurrent Modification",
            message: "The record was modified by another user. Please refresh and try again.",
            path: request.getDescription(false).replace("uri=", "")
        )

        return new ResponseEntity<>(errorResponse, HttpStatus.CONFLICT)
    }

    /**
     * Handle database constraint violations (foreign key, unique constraint, etc.).
     * Indicates data integrity issues.
     */
    @ExceptionHandler(DataIntegrityViolationException)
    ResponseEntity<ErrorResponse> handleDataIntegrityException(
            DataIntegrityViolationException ex,
            WebRequest request) {

        String message = ex.mostSpecificCause?.message ?: ex.message
        String errorType = categorizeConstraintError(message)

        ErrorResponse errorResponse = new ErrorResponse(
            timestamp: LocalDateTime.now(),
            status: HttpStatus.BAD_REQUEST.value(),
            error: errorType,
            message: "Database constraint violation: $message",
            path: request.getDescription(false).replace("uri=", "")
        )

        return new ResponseEntity<>(errorResponse, HttpStatus.BAD_REQUEST)
    }

    /**
     * Handle all other unexpected exceptions.
     */
    @ExceptionHandler(Exception)
    ResponseEntity<ErrorResponse> handleGeneralException(
            Exception ex,
            WebRequest request) {

        ErrorResponse errorResponse = new ErrorResponse(
            timestamp: LocalDateTime.now(),
            status: HttpStatus.INTERNAL_SERVER_ERROR.value(),
            error: "Internal Server Error",
            message: "An unexpected error occurred. Please contact support.",
            path: request.getDescription(false).replace("uri=", "")
        )

        // Log the full exception for debugging (in production, use proper logging)
        ex.printStackTrace()

        return new ResponseEntity<>(errorResponse, HttpStatus.INTERNAL_SERVER_ERROR)
    }

    /**
     * Categorize business logic errors by message content.
     * Helps classify what type of business rule was violated.
     */
    private String categorizeBusinessError(String message) {
        if (!message) return "Business Logic Error"

        return switch (message) {
            case { it.contains("stock") || it.contains("inventory") } ->
                "Stock Validation Error"
            case { it.contains("credit limit") || it.contains("Credit limit") } ->
                "Credit Limit Exceeded"
            case { it.contains("advance") || it.contains("Advance") } ->
                "Advance Balance Error"
            case { it.contains("not found") || it.contains("Not found") } ->
                "Resource Not Found"
            case { it.contains("Party") || it.contains("party") } ->
                "Party Validation Error"
            case { it.contains("Transaction") || it.contains("transaction") } ->
                "Transaction Validation Error"
            case { it.contains("Payment") || it.contains("payment") } ->
                "Payment Validation Error"
            case { it.contains("limit") || it.contains("Limit") } ->
                "Limit Exceeded"
            default -> "Business Logic Error"
        }
    }

    /**
     * Categorize database constraint errors.
     */
    private String categorizeConstraintError(String message) {
        if (!message) return "Constraint Violation"

        return switch (message) {
            case { it.contains("UNIQUE") } ->
                "Unique Constraint Violation"
            case { it.contains("FOREIGN KEY") || it.contains("FK") } ->
                "Foreign Key Constraint Violation"
            case { it.contains("NOT NULL") } ->
                "Not Null Constraint Violation"
            case { it.contains("CHECK") } ->
                "Check Constraint Violation"
            default -> "Constraint Violation"
        }
    }

    /**
     * Map business error types to HTTP status codes.
     */
    private HttpStatus getHttpStatusForBusinessError(String errorType) {
        return switch (errorType) {
            case "Resource Not Found" ->
                HttpStatus.NOT_FOUND
            case { it.contains("Validation") || it.contains("Exceeded") || it.contains("Error") } ->
                HttpStatus.BAD_REQUEST
            default -> HttpStatus.BAD_REQUEST
        }
    }
}
