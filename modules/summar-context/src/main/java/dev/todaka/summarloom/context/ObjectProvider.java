package dev.todaka.summarloom.context;

import java.util.stream.Stream;

/** Looks up a dependency when it is needed. Injectable in place of the dependency itself. */
public interface ObjectProvider<T> {

    /** Returns the bean, or throws if there is none or more than one. */
    T getObject();

    /** Returns the bean, or null if there is none. */
    T getIfAvailable();

    /** Returns all matching beans in order. */
    Stream<T> orderedStream();
}
