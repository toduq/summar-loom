package dev.todaka.summarloom.sql;

/**
 * The transaction was rolled back although the caller wanted to commit it, because a method that took
 * part in it had failed.
 */
public class UnexpectedRollbackException extends TransactionException {

    public UnexpectedRollbackException() {
        super("The transaction was marked as rollback-only by a method that took part in it", null);
    }
}
