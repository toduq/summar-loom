package dev.todaka.summarloom.sql;

/** The database reported an error that fits no other category. */
public class UncategorizedSqlException extends DataAccessException {

    public UncategorizedSqlException(String message, Throwable cause) {
        super(message, cause);
    }

    public UncategorizedSqlException(String message, String sqlState, int errorCode) {
        super(message, sqlState, errorCode);
    }
}
