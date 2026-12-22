package dev.todaka.summarloom.logging;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** @param exception may be null */
record LogEvent(Instant timestamp, Level level, String logger, String thread, String message, Throwable exception,
        Map<String, String> context, Map<String, Object> attributes) {

    /** Virtual threads have no name by default. */
    static String nameOf(Thread thread) {
        return thread.getName().isEmpty() ? "thread-" + thread.threadId() : thread.getName();
    }

    /** Returns the attributes of the thread and those of the message together. */
    Map<String, Object> allAttributes() {
        var all = new LinkedHashMap<String, Object>(context);
        all.putAll(attributes);
        return all;
    }

    String stackTrace() {
        var trace = new StringWriter();
        try {
            exception.printStackTrace(new PrintWriter(trace));
        } catch (RuntimeException e) {
            // From an overridden method such as getMessage
            return exception.getClass().getName() + " (no stack trace: " + e.getClass().getName() + ")";
        }
        return trace.toString().stripTrailing();
    }
}
