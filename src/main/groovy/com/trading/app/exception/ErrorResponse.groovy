package com.trading.app.exception

import java.time.LocalDateTime

/**
 * Standard error response structure for all API errors.
 * Provides consistent error information across endpoints.
 */
class ErrorResponse {
    LocalDateTime timestamp
    Integer status
    String error
    String message
    String path
    Map<String, String> fieldErrors    // For validation errors
    String details                      // For detailed error info if needed

    ErrorResponse() {}

    ErrorResponse(LocalDateTime timestamp, Integer status, String error, String message, String path) {
        this.timestamp = timestamp
        this.status = status
        this.error = error
        this.message = message
        this.path = path
    }

    @Override
    String toString() {
        "ErrorResponse{" +
            "timestamp=$timestamp" +
            ", status=$status" +
            ", error='$error'" +
            ", message='$message'" +
            ", path='$path'" +
            (fieldErrors ? ", fieldErrors=$fieldErrors" : "") +
            "}"
    }
}
