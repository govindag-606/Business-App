package com.trading.app.exception

class InvalidProductException extends RuntimeException {
    InvalidProductException(String message) {
        super(message)
    }

    InvalidProductException(String message, Throwable cause) {
        super(message, cause)
    }
}
