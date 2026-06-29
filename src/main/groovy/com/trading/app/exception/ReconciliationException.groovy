package com.trading.app.exception

class ReconciliationException extends RuntimeException {
    ReconciliationException(String message) {
        super(message)
    }

    ReconciliationException(String message, Throwable cause) {
        super(message, cause)
    }
}
