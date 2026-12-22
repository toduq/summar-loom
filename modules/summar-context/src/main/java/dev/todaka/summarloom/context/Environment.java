package dev.todaka.summarloom.context;

import java.util.List;

/** The configuration of the application. Names are matched loosely, so that SERVER_PORT sets server.port. */
public interface Environment {

    /** Returns the value with its placeholders resolved, or null. */
    String getProperty(String name);

    default String getProperty(String name, String defaultValue) {
        String value = getProperty(name);
        return value == null ? defaultValue : value;
    }

    /** Returns the value converted to the type, or null. */
    <T> T getProperty(String name, Class<T> type);

    default <T> T getProperty(String name, Class<T> type, T defaultValue) {
        T value = getProperty(name, type);
        return value == null ? defaultValue : value;
    }

    default String getRequiredProperty(String name) {
        String value = getProperty(name);
        if (value == null) {
            throw new IllegalStateException("Required property '" + name + "' is not set");
        }
        return value;
    }

    /** Replaces the placeholders in a text such as {@code "${host}:${port:80}"}. */
    String resolvePlaceholders(String text);

    List<String> getActiveProfiles();
}
