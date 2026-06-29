package com.trading.app.exception

class DataPortabilityException extends DomainException {
    DataPortabilityException(String message) {
        super(message)
    }

    DataPortabilityException(String message, Throwable cause) {
        super(message, cause)
    }
}
