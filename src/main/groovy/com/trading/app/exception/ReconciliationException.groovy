package com.trading.app.exception

class ReconciliationException extends DomainException {
    ReconciliationException(String message) {
        super(message)
    }

    ReconciliationException(String message, Throwable cause) {
        super(message, cause)
    }
}
