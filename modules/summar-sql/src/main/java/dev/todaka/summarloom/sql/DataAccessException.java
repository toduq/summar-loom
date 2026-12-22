package dev.todaka.summarloom.sql;

/**
 * An error while accessing a database. The subclasses tell the reason independently of the database.
 */
public class DataAccessException extends RuntimeException {

    private final String sqlState;
    private final int errorCode;

    public DataAccessException(String message, Throwable cause) {
        super(message, cause);
        this.sqlState = null;
        this.errorCode = 0;
    }

    /** Creates an exception for an error reported by the database. */
    public DataAccessException(String message, String sqlState, int errorCode) {
        super(message + " (SQLSTATE " + sqlState + (errorCode == 0 ? "" : ", error " + errorCode) + ")");
        this.sqlState = sqlState;
        this.errorCode = errorCode;
    }

    /** Returns the SQLSTATE reported by the database, or null if the error has another origin. */
    public String getSqlState() {
        return sqlState;
    }

    /** Returns the error code reported by the database, or 0 if the error has another origin. */
    public int getErrorCode() {
        return errorCode;
    }
}
