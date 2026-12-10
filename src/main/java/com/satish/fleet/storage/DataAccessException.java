package com.satish.fleet.storage;

/** Unchecked wrapper for storage-adapter failures (JDBC, Redis). */
public class DataAccessException extends RuntimeException {

    public DataAccessException(String message, Throwable cause) {
        super(message, cause);
    }
}
