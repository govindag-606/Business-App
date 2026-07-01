package com.trading.app.exception

class InvalidPartyException extends DomainException {
    InvalidPartyException(String message) {
        super(message)
    }

    InvalidPartyException(String message, Throwable cause) {
        super(message, cause)
    }
}
