package dev.todaka.summarloom.logging;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/** A message with attributes. Nothing is written until one of the {@code log} methods is called. */
public final class LogEventBuilder {

    /** Ignores everything, because the level is not enabled. */
    static final LogEventBuilder DISABLED = new LogEventBuilder(null, null);

    private final Logger logger;
    private final Level level;
    private final Map<String, Object> attributes = new LinkedHashMap<>();
    private Throwable cause;

    LogEventBuilder(Logger logger, Level level) {
        this.logger = logger;
        this.level = level;
    }

    /**
     * Adds an attribute, which wins over one of the same name in the {@link MDC}. Numbers, booleans,
     * maps, collections, and arrays keep their structure; anything else is written as the text
     * returned by {@code toString()}.
     */
    public LogEventBuilder addKeyValue(String key, Object value) {
        Objects.requireNonNull(key, "key");
        if (logger != null) {
            attributes.put(key, value);
        }
        return this;
    }

    public LogEventBuilder setCause(Throwable cause) {
        if (logger != null) {
            this.cause = cause;
        }
        return this;
    }

    public void log(String message) {
        if (logger != null) {
            logger.log(level, message, cause, attributes);
        }
    }

    /** Creates the message only if it is written. */
    public void log(Supplier<String> message) {
        if (logger != null) {
            logger.log(level, message, cause, attributes);
        }
    }
}
