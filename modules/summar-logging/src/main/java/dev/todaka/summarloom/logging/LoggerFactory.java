package dev.todaka.summarloom.logging;

/** Returns loggers. There is one for each name. */
public final class LoggerFactory {

    private LoggerFactory() {}

    /** Returns the logger named after the class. */
    public static Logger getLogger(Class<?> type) {
        return getLogger(type.getName());
    }

    public static Logger getLogger(String name) {
        return LoggingSystem.getLogger(name);
    }
}
