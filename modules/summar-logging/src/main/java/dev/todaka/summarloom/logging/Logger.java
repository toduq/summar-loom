package dev.todaka.summarloom.logging;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Writes messages if their level is enabled.
 *
 * <pre>{@code
 * private static final Logger log = LoggerFactory.getLogger(OrderService.class);
 *
 * log.info("Order " + id + " accepted");
 * log.debug(() -> "Order: " + describe(order)); // describe is only called if DEBUG is enabled
 * log.error("Cannot ship order " + id, exception);
 * log.atInfo().addKeyValue("orderId", id).log("Order accepted");
 * }</pre>
 *
 * <p>Messages are complete texts; placeholders such as <code>{}</code> have no meaning. Logging never throws an
 * exception, not even if the supplier of a message does.
 */
public final class Logger {

    private final String name;
    private volatile Level threshold;

    Logger(String name, Level threshold) {
        this.name = name;
        this.threshold = threshold;
    }

    public String getName() {
        return name;
    }

    void setThreshold(Level threshold) {
        this.threshold = threshold;
    }

    public boolean isEnabled(Level level) {
        return level != Level.OFF && level.compareTo(threshold) >= 0;
    }

    public void trace(String message) {
        log(Level.TRACE, message, null, Map.of());
    }

    public void trace(String message, Throwable exception) {
        log(Level.TRACE, message, exception, Map.of());
    }

    /** Creates the message only if it is written. */
    public void trace(Supplier<String> message) {
        log(Level.TRACE, message, null, Map.of());
    }

    /** Creates the message only if it is written. */
    public void trace(Supplier<String> message, Throwable exception) {
        log(Level.TRACE, message, exception, Map.of());
    }

    public void debug(String message) {
        log(Level.DEBUG, message, null, Map.of());
    }

    public void debug(String message, Throwable exception) {
        log(Level.DEBUG, message, exception, Map.of());
    }

    /** Creates the message only if it is written. */
    public void debug(Supplier<String> message) {
        log(Level.DEBUG, message, null, Map.of());
    }

    /** Creates the message only if it is written. */
    public void debug(Supplier<String> message, Throwable exception) {
        log(Level.DEBUG, message, exception, Map.of());
    }

    public void info(String message) {
        log(Level.INFO, message, null, Map.of());
    }

    public void info(String message, Throwable exception) {
        log(Level.INFO, message, exception, Map.of());
    }

    /** Creates the message only if it is written. */
    public void info(Supplier<String> message) {
        log(Level.INFO, message, null, Map.of());
    }

    /** Creates the message only if it is written. */
    public void info(Supplier<String> message, Throwable exception) {
        log(Level.INFO, message, exception, Map.of());
    }

    public void warn(String message) {
        log(Level.WARN, message, null, Map.of());
    }

    public void warn(String message, Throwable exception) {
        log(Level.WARN, message, exception, Map.of());
    }

    /** Creates the message only if it is written. */
    public void warn(Supplier<String> message) {
        log(Level.WARN, message, null, Map.of());
    }

    /** Creates the message only if it is written. */
    public void warn(Supplier<String> message, Throwable exception) {
        log(Level.WARN, message, exception, Map.of());
    }

    public void error(String message) {
        log(Level.ERROR, message, null, Map.of());
    }

    public void error(String message, Throwable exception) {
        log(Level.ERROR, message, exception, Map.of());
    }

    /** Creates the message only if it is written. */
    public void error(Supplier<String> message) {
        log(Level.ERROR, message, null, Map.of());
    }

    /** Creates the message only if it is written. */
    public void error(Supplier<String> message, Throwable exception) {
        log(Level.ERROR, message, exception, Map.of());
    }

    public LogEventBuilder atTrace() {
        return atLevel(Level.TRACE);
    }

    public LogEventBuilder atDebug() {
        return atLevel(Level.DEBUG);
    }

    public LogEventBuilder atInfo() {
        return atLevel(Level.INFO);
    }

    public LogEventBuilder atWarn() {
        return atLevel(Level.WARN);
    }

    public LogEventBuilder atError() {
        return atLevel(Level.ERROR);
    }

    /** Begins a message with attributes of its own. */
    public LogEventBuilder atLevel(Level level) {
        return isEnabled(level) ? new LogEventBuilder(this, level) : LogEventBuilder.DISABLED;
    }

    void log(Level level, Supplier<String> message, Throwable exception, Map<String, Object> attributes) {
        Objects.requireNonNull(message, "message");
        if (!isEnabled(level)) {
            return;
        }
        String text;
        try {
            text = message.get();
        } catch (RuntimeException e) {
            text = "Cannot create the log message";
            if (exception == null) {
                exception = e;
            } else {
                text += ": " + e.getClass().getName();
            }
        }
        log(level, text, exception, attributes);
    }

    void log(Level level, String message, Throwable exception, Map<String, Object> attributes) {
        if (isEnabled(level)) {
            LoggingSystem.write(new LogEvent(Instant.now(), level, name, LogEvent.nameOf(Thread.currentThread()),
                    String.valueOf(message), exception, MDC.current(), attributes));
        }
    }
}
