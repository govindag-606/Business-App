package com.trading.app.exception

class BusinessRuleViolationException extends RuntimeException {
    BusinessRuleViolationException(String message) {
        super(message)
    }

    BusinessRuleViolationException(String message, Throwable cause) {
        super(message, cause)
    }
}
