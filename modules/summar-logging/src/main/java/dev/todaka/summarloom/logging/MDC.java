package dev.todaka.summarloom.logging;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * The mapped diagnostic context: attributes of the current thread that are added to everything it
 * logs, such as the ID of a request.
 *
 * <p>Other threads do not inherit the attributes. To pass them on, call {@link #getCopyOfContextMap}
 * and then {@link #setContextMap} in the new thread.
 */
public final class MDC {

    /** Undoes a change of the context. */
    @FunctionalInterface
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }

    /** The maps are never modified, so that log events can refer to them. */
    private static final ThreadLocal<Map<String, String>> CONTEXT = new ThreadLocal<>();

    private MDC() {}

    static Map<String, String> current() {
        Map<String, String> context = CONTEXT.get();
        return context == null ? Map.of() : context;
    }

    /** Sets an attribute, or removes it if the value is null. */
    public static void put(String key, String value) {
        Objects.requireNonNull(key, "key");
        var changed = new LinkedHashMap<>(current());
        if (value == null) {
            changed.remove(key);
        } else {
            changed.put(key, value);
        }
        set(changed);
    }

    /**
     * Sets an attribute until the returned scope is closed, which restores the previous value.
     *
     * <pre>{@code
     * try (var _ = MDC.putCloseable("orderId", id)) {
     *     ...
     * }
     * }</pre>
     */
    public static Scope putCloseable(String key, String value) {
        String previous = get(key);
        put(key, value);
        return () -> put(key, previous);
    }

    /** Returns the value, or null. */
    public static String get(String key) {
        return current().get(Objects.requireNonNull(key, "key"));
    }

    public static void remove(String key) {
        put(key, null);
    }

    public static void clear() {
        CONTEXT.remove();
    }

    /** Returns all attributes of the current thread; empty if there are none. */
    public static Map<String, String> getCopyOfContextMap() {
        return new LinkedHashMap<>(current());
    }

    /** Replaces all attributes of the current thread. */
    public static void setContextMap(Map<String, String> context) {
        var copy = new LinkedHashMap<>(context);
        copy.values().removeIf(Objects::isNull);
        set(copy);
    }

    private static void set(Map<String, String> context) {
        if (context.isEmpty()) {
            CONTEXT.remove();
        } else {
            CONTEXT.set(Collections.unmodifiableMap(context));
        }
    }
}
