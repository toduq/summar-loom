package dev.todaka.summarloom.sql;

/** A value cannot be converted to the requested type without losing information. */
public class TypeMismatchDataAccessException extends DataAccessException {

    public TypeMismatchDataAccessException(String message, Throwable cause) {
        super(message, cause);
    }

    public TypeMismatchDataAccessException(String message, String sqlState, int errorCode) {
        super(message, sqlState, errorCode);
    }
}
