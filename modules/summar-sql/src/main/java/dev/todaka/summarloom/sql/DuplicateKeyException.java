package dev.todaka.summarloom.sql;

/** A unique index already contains the key. */
public class DuplicateKeyException extends DataIntegrityViolationException {

    public DuplicateKeyException(String message, Throwable cause) {
        super(message, cause);
    }

    public DuplicateKeyException(String message, String sqlState, int errorCode) {
        super(message, sqlState, errorCode);
    }
}
