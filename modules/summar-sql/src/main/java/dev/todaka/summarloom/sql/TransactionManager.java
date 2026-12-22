package dev.todaka.summarloom.sql;

import dev.todaka.summarloom.core.Deadline;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Starts and completes transactions, which belong to the current thread. Applications normally use
 * {@link Transactional} or {@link TransactionTemplate} instead.
 */
public final class TransactionManager {

    static final class Transaction {
        final Connection connection;
        final Deadline deadline;
        boolean rollbackOnly;

        private Transaction(Connection connection, Deadline deadline) {
            this.connection = connection;
            this.deadline = deadline;
        }
    }

    private static final System.Logger LOG = System.getLogger(TransactionManager.class.getName());

    /** The current transaction for each data source. */
    private static final ThreadLocal<Map<DataSource, Transaction>> CURRENT = new ThreadLocal<>();

    private final DataSource dataSource;

    public TransactionManager(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /** Returns the transaction of the current thread, or null. */
    static Transaction current(DataSource dataSource) {
        var transactions = CURRENT.get();
        return transactions == null ? null : transactions.get(dataSource);
    }

    private void setCurrent(Transaction transaction) {
        var transactions = CURRENT.get();
        if (transaction != null) {
            if (transactions == null) {
                transactions = new IdentityHashMap<>();
                CURRENT.set(transactions);
            }
            transactions.put(dataSource, transaction);
        } else if (transactions != null) {
            transactions.remove(dataSource);
            if (transactions.isEmpty()) {
                CURRENT.remove();
            }
        }
    }

    /** Joins, starts, or suspends a transaction. The result must be committed or rolled back. */
    public TransactionStatus getTransaction(TransactionDefinition definition) {
        Transaction current = current(dataSource);
        return switch (definition.propagation()) {
            case REQUIRED -> current != null ? new TransactionStatus(current, current, false) : begin(definition, null);
            case REQUIRES_NEW -> begin(definition, current);
            case SUPPORTS -> new TransactionStatus(current, current, false);
            case MANDATORY -> {
                if (current == null) {
                    throw new TransactionException("A transaction is required, but there is none", null);
                }
                yield new TransactionStatus(current, current, false);
            }
            case NOT_SUPPORTED -> {
                setCurrent(null);
                yield new TransactionStatus(null, current, false);
            }
            case NEVER -> {
                if (current != null) {
                    throw new TransactionException("There must be no transaction, but there is one", null);
                }
                yield new TransactionStatus(null, null, false);
            }
        };
    }

    private TransactionStatus begin(TransactionDefinition definition, Transaction suspended) {
        Deadline deadline = definition.timeout() == null ? null : Deadline.after(definition.timeout());
        Connection connection = dataSource.getConnection();
        try {
            connection.begin(definition.isolation(), definition.readOnly());
        } catch (Throwable e) {
            connection.close();
            throw e;
        }
        var transaction = new Transaction(connection, deadline);
        setCurrent(transaction);
        return new TransactionStatus(transaction, suspended, true);
    }

    /**
     * Commits the transaction if it was started for this status. Rolls it back instead if the status
     * was marked as rollback-only.
     *
     * @throws UnexpectedRollbackException if it was rolled back because of another method
     * @throws UnknownTransactionOutcomeException if the connection was lost while committing
     */
    public void commit(TransactionStatus status) {
        if (status.isRollbackRequested()) {
            rollback(status);
            return;
        }
        complete(status);
        if (!status.isNewTransaction()) {
            return;
        }
        try (Connection connection = status.transaction.connection) {
            if (status.transaction.rollbackOnly) {
                connection.rollback();
                throw new UnexpectedRollbackException();
            }
            try {
                connection.commit();
            } catch (DataAccessResourceFailureException | QueryTimeoutException e) {
                throw new UnknownTransactionOutcomeException(e);
            }
        }
    }

    /** Rolls the transaction back, or requires that of the caller to be rolled back. */
    public void rollback(TransactionStatus status) {
        complete(status);
        if (!status.isNewTransaction()) {
            status.setRollbackOnly();
            return;
        }
        // If rolling back fails, the pool closes the connection, which has the same effect
        try (Connection connection = status.transaction.connection) {
            connection.rollback();
        } catch (DataAccessException e) {
            LOG.log(System.Logger.Level.DEBUG, "Cannot roll back; closing the connection instead", e);
        }
    }

    private void complete(TransactionStatus status) {
        if (status.completed) {
            throw new IllegalStateException("The transaction is already completed");
        }
        status.completed = true;
        setCurrent(status.suspended);
    }
}
