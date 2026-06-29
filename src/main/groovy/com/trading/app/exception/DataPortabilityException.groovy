package com.trading.app.exception

class DataPortabilityException extends RuntimeException {
    DataPortabilityException(String message) {
        super(message)
    }

    DataPortabilityException(String message, Throwable cause) {
        super(message, cause)
    }
}
