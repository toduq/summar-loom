package dev.todaka.summarloom.web;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Binds a parameter to a variable of the path. */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PARAMETER)
public @interface PathVariable {

    /** The name of the variable. By default, it is the name of the parameter. */
    String value() default "";

    /** An alias for {@link #value}. */
    String name() default "";

    /** Whether the request is rejected if the value is absent. */
    boolean required() default true;
}
