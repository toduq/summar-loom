package dev.todaka.summarloom.context;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Marks a class that declares beans with {@link Bean} methods. */
@Component
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface Configuration {

    /** The name of the bean. By default, it is derived from the class name. */
    String value() default "";

    /**
     * Whether calls between {@link Bean} methods return the shared bean instead of creating a new
     * instance. Requires a class that is not final.
     */
    boolean proxyBeanMethods() default true;
}
