package dev.todaka.summarloom.sql;

/** A constraint or the type of a column does not allow the change. */
public class DataIntegrityViolationException extends DataAccessException {

    public DataIntegrityViolationException(String message, Throwable cause) {
        super(message, cause);
    }

    public DataIntegrityViolationException(String message, String sqlState, int errorCode) {
        super(message, sqlState, errorCode);
    }
}
