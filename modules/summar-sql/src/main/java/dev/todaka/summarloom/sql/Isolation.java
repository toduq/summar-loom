package dev.todaka.summarloom.sql;

/** How far a transaction is isolated from others that run at the same time. */
public enum Isolation {
    /** The default of the database. */
    DEFAULT,
    READ_UNCOMMITTED,
    READ_COMMITTED,
    REPEATABLE_READ,
    SERIALIZABLE
}
