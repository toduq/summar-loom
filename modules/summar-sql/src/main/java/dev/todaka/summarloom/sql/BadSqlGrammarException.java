package dev.todaka.summarloom.sql;

/** The statement is invalid, for example because a table does not exist. */
public class BadSqlGrammarException extends DataAccessException {

    public BadSqlGrammarException(String message, Throwable cause) {
        super(message, cause);
    }

    public BadSqlGrammarException(String message, String sqlState, int errorCode) {
        super(message, sqlState, errorCode);
    }
}
