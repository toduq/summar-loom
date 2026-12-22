package dev.todaka.summarloom.sql;

/**
 * The connection was lost while committing. The changes may have been saved or not; only a look into
 * the database can tell. Never repeat the transaction blindly.
 */
public class UnknownTransactionOutcomeException extends TransactionException {

    public UnknownTransactionOutcomeException(Throwable cause) {
        super("The connection was lost while committing; the transaction may have succeeded or not", cause);
    }
}
