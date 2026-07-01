package com.trading.app.exception

class BusinessRuleViolationException extends DomainException {
    BusinessRuleViolationException(String message) {
        super(message)
    }

    BusinessRuleViolationException(String message, Throwable cause) {
        super(message, cause)
    }
}
