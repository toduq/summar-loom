package dev.todaka.summarloom.sql;

/** The database cannot be reached, or the connection was lost. */
public class DataAccessResourceFailureException extends DataAccessException {

    public DataAccessResourceFailureException(String message, Throwable cause) {
        super(message, cause);
    }

    public DataAccessResourceFailureException(String message, String sqlState, int errorCode) {
        super(message, sqlState, errorCode);
    }
}
