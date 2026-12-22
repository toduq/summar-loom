package dev.todaka.summarloom.sql;

/** A transaction could not be started or completed. */
public class TransactionException extends RuntimeException {

    public TransactionException(String message, Throwable cause) {
        super(message, cause);
    }
}
