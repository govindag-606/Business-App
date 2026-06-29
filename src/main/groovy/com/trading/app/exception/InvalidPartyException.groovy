package com.trading.app.exception

class InvalidPartyException extends RuntimeException {
    InvalidPartyException(String message) {
        super(message)
    }

    InvalidPartyException(String message, Throwable cause) {
        super(message, cause)
    }
}
