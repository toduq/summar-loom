package dev.todaka.summarloom.sql;

import java.time.Duration;
import java.util.List;

/**
 * A connection to a database. Must be used by one thread at a time, except for {@link #abort()}.
 *
 * <p>Applications normally use {@link JdbcClient} or {@link JdbcTemplate} instead.
 */
public interface Connection extends AutoCloseable {

    /**
     * Runs a statement that returns rows. They are read from the database while iterating, and no
     * other statement can run before the result is closed.
     *
     * @param parameters the values for the question marks in the statement
     * @param timeout the time until the last row must have been read, or null for no limit
     */
    ResultSet query(String sql, List<?> parameters, Duration timeout);

    /** Runs a statement that returns no rows. */
    UpdateResult update(String sql, List<?> parameters, Duration timeout);

    /**
     * Runs an insert and returns the generated keys.
     *
     * @param keyColumns the names of the columns to return, or an empty list for the default of the database
     */
    UpdateResult updateReturningKeys(String sql, List<?> parameters, List<String> keyColumns, Duration timeout);

    /** Starts a transaction. Without one, every statement is committed immediately. */
    void begin(Isolation isolation, boolean readOnly);

    /** Commits the transaction. If this fails with a lost connection, the outcome is unknown. */
    void commit();

    void rollback();

    /**
     * Whether the connection can be handed to another user: it works, no result is open, and no
     * transaction is in progress.
     */
    boolean isReusable();

    /** Asks the server whether the connection still works. */
    boolean isValid(Duration timeout);

    /** Closes the connection immediately. Can be called by any thread. */
    void abort();

    @Override
    void close();
}
