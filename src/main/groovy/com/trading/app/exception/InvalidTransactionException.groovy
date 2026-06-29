package com.trading.app.exception

class InvalidTransactionException extends DomainException {
    InvalidTransactionException(String message) {
        super(message)
    }

    InvalidTransactionException(String message, Throwable cause) {
        super(message, cause)
    }
}
