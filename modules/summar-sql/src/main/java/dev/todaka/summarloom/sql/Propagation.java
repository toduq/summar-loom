package dev.todaka.summarloom.sql;

/** What to do if a transaction is already in progress, or if there is none. */
public enum Propagation {
    /** Takes part in the current transaction, or starts one. */
    REQUIRED,
    /** Always starts a transaction. Needs a second connection while the current one is suspended. */
    REQUIRES_NEW,
    /** Takes part in the current transaction, or runs without one. */
    SUPPORTS,
    /** Takes part in the current transaction, and fails if there is none. */
    MANDATORY,
    /** Runs without a transaction, suspending the current one. */
    NOT_SUPPORTED,
    /** Fails if there is a current transaction. */
    NEVER
}
