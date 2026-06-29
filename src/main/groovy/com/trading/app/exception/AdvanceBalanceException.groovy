package com.trading.app.exception

class AdvanceBalanceException extends RuntimeException {
    AdvanceBalanceException(String message) {
        super(message)
    }

    AdvanceBalanceException(String message, Throwable cause) {
        super(message, cause)
    }
}
