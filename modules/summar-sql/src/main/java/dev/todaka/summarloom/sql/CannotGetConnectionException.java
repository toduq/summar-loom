package dev.todaka.summarloom.sql;

/** No connection could be opened, or none became available in time. */
public class CannotGetConnectionException extends DataAccessResourceFailureException {

    public CannotGetConnectionException(String message, Throwable cause) {
        super(message, cause);
    }

    public CannotGetConnectionException(String message, String sqlState, int errorCode) {
        super(message, sqlState, errorCode);
    }
}
