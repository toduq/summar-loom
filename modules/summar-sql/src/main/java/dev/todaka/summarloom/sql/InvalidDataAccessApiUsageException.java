package dev.todaka.summarloom.sql;

/** The API was used incorrectly, for example with too few parameters. */
public class InvalidDataAccessApiUsageException extends DataAccessException {

    public InvalidDataAccessApiUsageException(String message, Throwable cause) {
        super(message, cause);
    }

    public InvalidDataAccessApiUsageException(String message, String sqlState, int errorCode) {
        super(message, sqlState, errorCode);
    }
}
