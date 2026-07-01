package com.trading.app.exception

class InvalidProductException extends DomainException {
    InvalidProductException(String message) {
        super(message)
    }

    InvalidProductException(String message, Throwable cause) {
        super(message, cause)
    }
}
