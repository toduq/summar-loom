package dev.todaka.summarloom.context;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Marks a method of a {@link Configuration} class whose return value becomes a bean. */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Bean {

    /** The name of the bean. By default, it is the name of the method. */
    String value() default "";

    /** A method to call after the dependencies have been injected. */
    String initMethod() default "";

    /** A method to call on shutdown. Without it, {@link AutoCloseable} beans are closed. */
    String destroyMethod() default "";
}
