package dev.todaka.summarloom.sql;

/** The statement was the victim of a deadlock, or waited too long for a lock. Trying again may help. */
public class CannotAcquireLockException extends DataAccessException {

    public CannotAcquireLockException(String message, Throwable cause) {
        super(message, cause);
    }

    public CannotAcquireLockException(String message, String sqlState, int errorCode) {
        super(message, sqlState, errorCode);
    }
}
