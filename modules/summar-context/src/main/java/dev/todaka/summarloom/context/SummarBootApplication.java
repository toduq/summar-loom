package dev.todaka.summarloom.context;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Marks the main class. Beans are searched in its package and all packages below. */
@Configuration
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface SummarBootApplication {

    /** The packages to scan instead of the package of the annotated class. */
    String[] scanBasePackages() default {};

    /** Auto-configurations that must not be applied. */
    Class<?>[] exclude() default {};
}
