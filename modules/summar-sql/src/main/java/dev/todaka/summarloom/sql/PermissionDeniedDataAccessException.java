package dev.todaka.summarloom.sql;

/** The database user lacks a privilege. */
public class PermissionDeniedDataAccessException extends DataAccessException {

    public PermissionDeniedDataAccessException(String message, Throwable cause) {
        super(message, cause);
    }

    public PermissionDeniedDataAccessException(String message, String sqlState, int errorCode) {
        super(message, sqlState, errorCode);
    }
}
