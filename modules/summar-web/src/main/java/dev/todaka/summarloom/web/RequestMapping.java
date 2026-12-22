package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.HttpMethod;
import dev.todaka.summarloom.http.MediaType;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Maps requests to a method, or sets common attributes for all methods of a class. */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface RequestMapping {

    /** The paths, such as {@code "/users/{id}"}. Appended to those of the class. */
    String[] value() default {};

    /** An alias for {@link #value}. */
    String[] path() default {};

    /** The request methods. By default, all of them. */
    HttpMethod[] method() default {};

    /** The accepted content types of the request, such as {@link MediaType#APPLICATION_JSON_VALUE}. */
    String[] consumes() default {};

    /** The content types of the response. */
    String[] produces() default {};
}
