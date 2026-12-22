package dev.todaka.summarloom.sql;

/** A query returned no rows although one is required. */
public class EmptyResultDataAccessException extends IncorrectResultSizeDataAccessException {

    public EmptyResultDataAccessException() {
        super("Expected one row, but there is none");
    }
}
