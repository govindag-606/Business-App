package com.trading.app.exception

class ValidationException extends DomainException {
    ValidationException(String message) {
        super(message)
    }

    ValidationException(String message, Throwable cause) {
        super(message, cause)
    }
}
