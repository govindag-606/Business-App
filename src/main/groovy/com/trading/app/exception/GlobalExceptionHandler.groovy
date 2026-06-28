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
import jakarta.persistence.RollbackException
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.validation.ConstraintViolationException
import org.springframework.web.servlet.FlashMap
import org.springframework.web.servlet.support.RequestContextUtils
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
     * Handle JPA rollback exceptions (entity validation failures).
     * These occur when entity validations fail during transaction commit.
     */
    @ExceptionHandler(RollbackException)
    ResponseEntity<ErrorResponse> handleRollbackException(
            RollbackException ex,
            WebRequest request) {

        // Dig deep into the exception chain to find the root cause
        Throwable cause = ex.cause
        String errorMessage = null
        String rootCauseMessage = ex.message

        if (cause != null) {
            rootCauseMessage = cause.message
            // Check for constraint violation or validation errors
            if (cause instanceof ConstraintViolationException) {
                Map<String, String> fieldErrors = [:]
                ((ConstraintViolationException)cause).constraintViolations.forEach { violation ->
                    String fieldName = violation.propertyPath.toString()
                    String message = violation.message
                    fieldErrors[fieldName] = message
                }
                ErrorResponse errorResponse = new ErrorResponse(
                    timestamp: LocalDateTime.now(),
                    status: HttpStatus.BAD_REQUEST.value(),
                    error: "Validation Error",
                    message: "Validation failed. Please check the field errors.",
                    path: request.getDescription(false).replace("uri=", ""),
                    fieldErrors: fieldErrors
                )
                return new ResponseEntity<>(errorResponse, HttpStatus.BAD_REQUEST)
            }
        }

        errorMessage = extractValidationMessage(rootCauseMessage)

        ErrorResponse errorResponse = new ErrorResponse(
            timestamp: LocalDateTime.now(),
            status: HttpStatus.BAD_REQUEST.value(),
            error: "Validation Error",
            message: errorMessage ?: "Transaction validation failed. Please check your input: " + rootCauseMessage,
            path: request.getDescription(false).replace("uri=", "")
        )

        return new ResponseEntity<>(errorResponse, HttpStatus.BAD_REQUEST)
    }

    /**
     * Handle constraint violation exceptions (validation failures).
     * These occur when entity @NotNull, @NotBlank, @Pattern validations fail.
     */
    @ExceptionHandler(ConstraintViolationException)
    ResponseEntity<ErrorResponse> handleConstraintViolationException(
            ConstraintViolationException ex,
            WebRequest request) {

        Map<String, String> fieldErrors = [:]
        ex.constraintViolations.forEach { violation ->
            String fieldName = violation.propertyPath.toString()
            String message = violation.message
            fieldErrors[fieldName] = message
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
     * Handle optimistic locking failures (concurrent modifications).
     * Indicates that the data was modified by another transaction.
     */
    @ExceptionHandler(ObjectOptimisticLockingFailureException)
    Object handleOptimisticLockingException(
            ObjectOptimisticLockingFailureException ex,
            HttpServletRequest req,
            HttpServletResponse res,
            WebRequest request) {

        String message = "The record was modified by another user. Please refresh and try again."

        // HTML form POST → redirect back to referer with a flash message. Keeps the
        // user inside the page they came from instead of dumping raw JSON in the browser.
        String accept = req.getHeader("Accept") ?: ""
        if (accept.contains("text/html")) {
            String referer = req.getHeader("Referer") ?: "/"
            FlashMap fm = new FlashMap()
            fm.put("flashError", message)
            RequestContextUtils.getFlashMapManager(req)?.saveOutputFlashMap(fm, req, res)
            res.sendRedirect(referer)
            return null
        }

        // AJAX / API → JSON 409 as before.
        ErrorResponse errorResponse = new ErrorResponse(
            timestamp: LocalDateTime.now(),
            status: HttpStatus.CONFLICT.value(),
            error: "Concurrent Modification",
            message: message,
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
        if (!message) return 'Business Logic Error'

        if (message.contains('stock') || message.contains('inventory'))
            return 'Stock Validation Error'
        if (message.contains('credit limit') || message.contains('Credit limit'))
            return 'Credit Limit Exceeded'
        if (message.contains('advance') || message.contains('Advance'))
            return 'Advance Balance Error'
        if (message.contains('not found') || message.contains('Not found'))
            return 'Resource Not Found'
        if (message.contains('Party') || message.contains('party'))
            return 'Party Validation Error'
        if (message.contains('Transaction') || message.contains('transaction'))
            return 'Transaction Validation Error'
        if (message.contains('Payment') || message.contains('payment'))
            return 'Payment Validation Error'
        if (message.contains('limit') || message.contains('Limit'))
            return 'Limit Exceeded'

        return 'Business Logic Error'
    }

    /**
     * Categorize database constraint errors.
     */
    private String categorizeConstraintError(String message) {
        if (!message) return 'Constraint Violation'

        if (message.contains('UNIQUE'))
            return 'Unique Constraint Violation'
        if (message.contains('FOREIGN KEY') || message.contains('FK'))
            return 'Foreign Key Constraint Violation'
        if (message.contains('NOT NULL'))
            return 'Not Null Constraint Violation'
        if (message.contains('CHECK'))
            return 'Check Constraint Violation'

        return 'Constraint Violation'
    }

    /**
     * Map business error types to HTTP status codes.
     */
    private HttpStatus getHttpStatusForBusinessError(String errorType) {
        if (errorType == 'Resource Not Found')
            return HttpStatus.NOT_FOUND

        if (errorType.contains('Validation') || errorType.contains('Exceeded') || errorType.contains('Error'))
            return HttpStatus.BAD_REQUEST

        return HttpStatus.BAD_REQUEST
    }

    /**
     * Extract validation message from nested exception causes.
     * Helps surface meaningful error messages from JPA constraint violations.
     */
    private String extractValidationMessage(String message) {
        if (!message) return null

        // Extract field-level validation messages
        if (message.contains('cannot be null'))
            return extractFieldName(message) + ' cannot be empty'
        if (message.contains('cannot be blank'))
            return extractFieldName(message) + ' cannot be empty'
        if (message.contains('must be'))
            return message
        if (message.contains('cannot exceed'))
            return message
        if (message.contains('Payment mode'))
            return 'Payment mode must be CASH, CHEQUE, ONLINE, or BANK_TRANSFER'
        if (message.contains('Payment type'))
            return 'Payment type must be RECEIVED or PAID'

        return message
    }

    /**
     * Extract field name from validation message.
     */
    private String extractFieldName(String message) {
        if (message.contains('party'))
            return 'Party'
        if (message.contains('amount'))
            return 'Amount'
        if (message.contains('date'))
            return 'Date'
        if (message.contains('type'))
            return 'Type'
        if (message.contains('mode'))
            return 'Mode'
        if (message.contains('description'))
            return 'Description'

        return 'Field'
    }
}
