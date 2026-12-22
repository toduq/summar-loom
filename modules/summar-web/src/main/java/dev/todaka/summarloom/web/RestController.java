package dev.todaka.summarloom.web;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Marks a class whose methods handle requests and return the response body. */
@Controller
@ResponseBody
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RestController {

    /** The name of the bean. By default, it is derived from the class name. */
    String value() default "";
}
