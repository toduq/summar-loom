package dev.todaka.summarloom.logging;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Decides which messages are written, and writes them to the standard output. The settings apply to
 * the whole JVM. {@code SummarApplication} takes them from the configuration of the application.
 */
public final class LoggingSystem {

    /** The name that sets the level of all loggers without a more specific one. */
    public static final String ROOT = "root";

    private static final Object LOCK = new Object();
    private static final Map<String, Logger> LOGGERS = new HashMap<>();
    private static Map<String, Level> levels = Map.of();
    private static volatile LogFormat format = LogFormat.TEXT;

    private LoggingSystem() {}

    /**
     * Replaces all settings, also for existing loggers.
     *
     * @param levels the levels of packages or classes, and of {@link #ROOT}, which is INFO by default
     */
    public static void configure(Map<String, Level> levels, LogFormat format) {
        Objects.requireNonNull(format, "format");
        var copy = new HashMap<String, Level>();
        levels.forEach((name, level) -> copy.put(
                name.equalsIgnoreCase(ROOT) ? "" : name, Objects.requireNonNull(level, "level")));
        synchronized (LOCK) {
            LoggingSystem.levels = copy;
            LoggingSystem.format = format;
            LOGGERS.values().forEach(logger -> logger.setThreshold(threshold(logger.getName())));
        }
    }

    static Logger getLogger(String name) {
        Objects.requireNonNull(name, "name");
        synchronized (LOCK) {
            return LOGGERS.computeIfAbsent(name, _ -> new Logger(name, threshold(name)));
        }
    }

    /** Returns the level of the logger itself, or that of the closest enclosing class or package. */
    private static Level threshold(String name) {
        String prefix = name;
        while (true) {
            Level level = levels.get(prefix);
            if (level != null) {
                return level;
            }
            if (prefix.isEmpty()) {
                return Level.INFO;
            }
            prefix = prefix.substring(0, Math.max(0, Math.max(prefix.lastIndexOf('.'), prefix.lastIndexOf('$'))));
        }
    }

    static void write(LogEvent event) {
        byte[] line = format.format(event).getBytes(StandardCharsets.UTF_8);
        // A single call, so that lines of different threads are not mixed. Does not throw I/O errors
        PrintStream out = System.out;
        out.write(line, 0, line.length);
        out.flush();
    }
}
