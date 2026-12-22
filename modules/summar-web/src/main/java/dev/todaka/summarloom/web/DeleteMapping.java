package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.MediaType;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Maps DELETE requests to a method. */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface DeleteMapping {

    /** The paths, such as {@code "/users/{id}"}. Appended to those of the class. */
    String[] value() default {};

    /** An alias for {@link #value}. */
    String[] path() default {};

    /** The accepted content types of the request, such as {@link MediaType#APPLICATION_JSON_VALUE}. */
    String[] consumes() default {};

    /** The content types of the response. */
    String[] produces() default {};
}
