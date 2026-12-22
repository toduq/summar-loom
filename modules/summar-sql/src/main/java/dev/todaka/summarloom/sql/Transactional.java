package dev.todaka.summarloom.sql;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Runs a method, or all public methods of a class, in a transaction. It is committed when the method
 * returns, and rolled back when it throws a {@link RuntimeException} or an {@link Error}.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
public @interface Transactional {

    Propagation propagation() default Propagation.REQUIRED;

    Isolation isolation() default Isolation.DEFAULT;

    /** The time limit in seconds, or -1 for none. */
    int timeout() default -1;

    boolean readOnly() default false;

    /** Further exceptions that cause a rollback. */
    Class<? extends Throwable>[] rollbackFor() default {};

    /** Exceptions that do not cause a rollback. */
    Class<? extends Throwable>[] noRollbackFor() default {};
}
