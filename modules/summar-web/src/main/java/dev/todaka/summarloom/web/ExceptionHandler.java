package dev.todaka.summarloom.web;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Marks a method that turns exceptions into responses, for its own controller or for all in a {@link ControllerAdvice}. */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ExceptionHandler {

    /** The exceptions to handle. By default, those declared as parameters. */
    Class<? extends Throwable>[] value() default {};
}
