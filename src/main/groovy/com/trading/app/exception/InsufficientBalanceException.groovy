package com.trading.app.exception

class InsufficientBalanceException extends RuntimeException {
    InsufficientBalanceException(String message) {
        super(message)
    }

    InsufficientBalanceException(String message, Throwable cause) {
        super(message, cause)
    }
}
