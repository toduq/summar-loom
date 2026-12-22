package dev.todaka.summarloom.context;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Registers a bean depending on a property. */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface ConditionalOnProperty {

    /** The name of the property. */
    String value();

    /** The required value. By default, any value except "false" matches. */
    String havingValue() default "";

    /** Whether the condition matches if the property is absent. */
    boolean matchIfMissing() default false;
}
