package com.trading.app.exception

class AdvanceBalanceException extends DomainException {
    AdvanceBalanceException(String message) {
        super(message)
    }

    AdvanceBalanceException(String message, Throwable cause) {
        super(message, cause)
    }
}
