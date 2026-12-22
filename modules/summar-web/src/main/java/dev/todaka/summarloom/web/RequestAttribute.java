package dev.todaka.summarloom.web;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Binds a parameter to an attribute of the request, which a filter or an interceptor has set. */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.PARAMETER)
public @interface RequestAttribute {

    /** The name of the attribute. By default, it is the name of the parameter. */
    String value() default "";

    /** An alias for {@link #value}. */
    String name() default "";

    /** Whether the request is rejected if the attribute is absent. */
    boolean required() default true;
}
