package dev.todaka.summarloom.context;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Sets the scope of a bean: {@value #SINGLETON} or {@value #PROTOTYPE}. */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface Scope {

    /** One shared instance. */
    String SINGLETON = "singleton";

    /** A new instance for every injection. Such beans are not destroyed by the container. */
    String PROTOTYPE = "prototype";

    String value() default SINGLETON;
}
