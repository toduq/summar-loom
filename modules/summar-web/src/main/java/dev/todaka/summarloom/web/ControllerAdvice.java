package dev.todaka.summarloom.web;

import dev.todaka.summarloom.context.Component;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Marks a class whose {@link ExceptionHandler} methods apply to all controllers. */
@Component
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface ControllerAdvice {

    /** The name of the bean. By default, it is derived from the class name. */
    String value() default "";
}
