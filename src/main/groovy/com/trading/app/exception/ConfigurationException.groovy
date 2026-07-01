package com.trading.app.exception

class ConfigurationException extends DomainException {
    ConfigurationException(String message) {
        super(message)
    }

    ConfigurationException(String message, Throwable cause) {
        super(message, cause)
    }
}
