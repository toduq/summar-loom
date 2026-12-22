package dev.todaka.summarloom.web;

import dev.todaka.summarloom.context.Component;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Marks a class whose methods handle requests. Usually {@link RestController} is more convenient. */
@Component
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Controller {

    /** The name of the bean. By default, it is derived from the class name. */
    String value() default "";
}
