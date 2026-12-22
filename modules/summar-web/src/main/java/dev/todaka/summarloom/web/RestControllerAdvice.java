package dev.todaka.summarloom.web;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** A {@link ControllerAdvice} whose methods return the response body. */
@ControllerAdvice
@ResponseBody
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RestControllerAdvice {

    /** The name of the bean. By default, it is derived from the class name. */
    String value() default "";
}
