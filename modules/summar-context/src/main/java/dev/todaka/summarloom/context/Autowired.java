package dev.todaka.summarloom.context;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Marks a constructor, field, or method whose dependencies are injected. Not needed on a sole constructor. */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.CONSTRUCTOR, ElementType.FIELD, ElementType.METHOD})
public @interface Autowired {

    /** Whether a missing dependency is an error. */
    boolean required() default true;
}
