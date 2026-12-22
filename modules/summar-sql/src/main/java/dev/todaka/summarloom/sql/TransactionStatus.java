package dev.todaka.summarloom.sql;

/** The part of a method in a transaction. */
public final class TransactionStatus {

    /** The transaction to work in, or null to work without one. */
    final TransactionManager.Transaction transaction;
    /** The transaction to continue afterwards, or null. */
    final TransactionManager.Transaction suspended;
    private final boolean newTransaction;
    boolean completed;
    /** Requested by the method itself, as opposed to another one in the same transaction. */
    private boolean rollbackOnly;

    TransactionStatus(TransactionManager.Transaction transaction, TransactionManager.Transaction suspended,
            boolean newTransaction) {
        this.transaction = transaction;
        this.suspended = suspended;
        this.newTransaction = newTransaction;
    }

    /** Whether the transaction was started for this method, and not by one of its callers. */
    public boolean isNewTransaction() {
        return newTransaction;
    }

    /** Requires the whole transaction to be rolled back in the end. */
    public void setRollbackOnly() {
        rollbackOnly = true;
        if (transaction != null && !newTransaction) {
            transaction.rollbackOnly = true;
        }
    }

    boolean isRollbackRequested() {
        return rollbackOnly;
    }

    public boolean isRollbackOnly() {
        return rollbackOnly || transaction != null && transaction.rollbackOnly;
    }
}
