package dev.todaka.summarloom.context;

import java.util.List;

/**
 * Contributes beans to every application that has the implementing library on its path. Found through
 * {@link java.util.ServiceLoader}.
 */
public interface AutoConfiguration {

    /**
     * Returns {@link Configuration} classes. They are processed after those of the application, so
     * that {@link ConditionalOnMissingBean} lets the application replace the beans.
     */
    List<Class<?>> configurations();
}
