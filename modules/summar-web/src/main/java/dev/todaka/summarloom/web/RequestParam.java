package dev.todaka.summarloom.web;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Binds a parameter to a query or form parameter. On a map without a name, binds all of them. */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PARAMETER)
public @interface RequestParam {

    /** The name of the request parameter. By default, it is the name of the parameter. */
    String value() default "";

    /** An alias for {@link #value}. */
    String name() default "";

    /** Whether the request is rejected if the value is absent. */
    boolean required() default true;

    /** The value to use if the request has none. Implies that the value is not required. */
    String defaultValue() default NO_DEFAULT;

    /** Stands for the absence of a default, because annotations cannot hold null. */
    String NO_DEFAULT = "\n\t\0";
}
