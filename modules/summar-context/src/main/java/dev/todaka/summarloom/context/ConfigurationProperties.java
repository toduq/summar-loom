package dev.todaka.summarloom.context;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Binds the properties below a prefix to a record or a JavaBean, which becomes a bean itself. */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface ConfigurationProperties {

    /** The prefix, such as {@code "app.mail"}. */
    String value();
}
