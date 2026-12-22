package dev.todaka.summarloom.sql;

/** A query returned another number of rows or columns than required. */
public class IncorrectResultSizeDataAccessException extends DataAccessException {

    public IncorrectResultSizeDataAccessException(String message) {
        super(message, null);
    }
}
