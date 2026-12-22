package dev.todaka.summarloom.sql;

/** A statement took too long and was stopped. */
public class QueryTimeoutException extends DataAccessException {

    public QueryTimeoutException(String message, Throwable cause) {
        super(message, cause);
    }

    public QueryTimeoutException(String message, String sqlState, int errorCode) {
        super(message, sqlState, errorCode);
    }
}
