package dev.todaka.summarloom.logging;

/** The severity of a message, from the lowest to the highest. */
public enum Level {
    TRACE,
    DEBUG,
    INFO,
    WARN,
    ERROR,
    /** Disables a logger. Messages cannot have this level. */
    OFF
}
