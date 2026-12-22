package dev.todaka.summarloom.sql;

/** Runs code in transactions. */
public final class TransactionTemplate {

    /** The code to run, which can throw checked exceptions of one type. */
    @FunctionalInterface
    public interface Callback<T, E extends Exception> {
        T doInTransaction(TransactionStatus status) throws E;
    }

    /** Like {@link Callback}, for code without a result. */
    @FunctionalInterface
    public interface VoidCallback<E extends Exception> {
        void doInTransaction(TransactionStatus status) throws E;
    }

    private final TransactionManager manager;
    private final TransactionDefinition definition;

    public TransactionTemplate(TransactionManager manager) {
        this(manager, TransactionDefinition.DEFAULT);
    }

    public TransactionTemplate(TransactionManager manager, TransactionDefinition definition) {
        this.manager = manager;
        this.definition = definition;
    }

    /** Commits when the code returns, and rolls back when it throws anything or requests it. */
    public <T, E extends Exception> T execute(Callback<T, E> action) throws E {
        TransactionStatus status = manager.getTransaction(definition);
        T result;
        try {
            result = action.doInTransaction(status);
        } catch (Throwable e) {
            manager.rollback(status);
            throw e;
        }
        manager.commit(status);
        return result;
    }

    public <E extends Exception> void executeWithoutResult(VoidCallback<E> action) throws E {
        execute(status -> {
            action.doInTransaction(status);
            return null;
        });
    }
}
