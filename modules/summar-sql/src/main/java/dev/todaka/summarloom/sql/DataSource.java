package dev.todaka.summarloom.sql;

/** Provides connections, usually from a pool. */
public interface DataSource {

    /**
     * Returns a connection that nobody else uses. The caller must close it.
     *
     * @throws CannotGetConnectionException if none is available in time
     */
    Connection getConnection();

    /** Whether a backslash escapes the next character in a string literal. */
    boolean hasBackslashEscapes();
}
