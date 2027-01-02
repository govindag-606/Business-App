package com.trading.app.exception

/** A restore failed and the data from before could not be put back: no page that reads the database works now. */
class RestoreFailedException extends RuntimeException {
    RestoreFailedException(String message) {
        super(message)
    }
}
