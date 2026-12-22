package dev.todaka.summarloom.json;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Controls which properties of a class are written. */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface JsonInclude {

    Include value() default Include.ALWAYS;

    enum Include {
        ALWAYS,
        /** Omits properties whose value is null or an empty {@link java.util.Optional}. */
        NON_NULL
    }
}
