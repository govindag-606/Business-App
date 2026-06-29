package com.trading.app.exception

class ConfigurationException extends RuntimeException {
    ConfigurationException(String message) {
        super(message)
    }

    ConfigurationException(String message, Throwable cause) {
        super(message, cause)
    }
}
