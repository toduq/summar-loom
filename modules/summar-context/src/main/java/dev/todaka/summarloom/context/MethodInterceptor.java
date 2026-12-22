package dev.todaka.summarloom.context;

import java.lang.reflect.Method;

/**
 * Runs code around the methods of other beans. Beans of this type apply to all beans that the
 * container creates by calling a constructor. The one with the lowest {@link Order} runs outermost.
 *
 * <p>The container creates a subclass for this purpose. Unlike in Spring, calls between the methods
 * of the same object are therefore intercepted, too.
 */
public interface MethodInterceptor {

    /** Tells whether to intercept a method. Called once for each method at startup. */
    boolean matches(Class<?> beanType, Method method);

    /** Called instead of the method. Returns the result for the caller. */
    Object invoke(Invocation invocation) throws Throwable;

    /** A call to an intercepted method. */
    interface Invocation {

        Class<?> getBeanType();

        Method getMethod();

        /** Runs the next interceptor or the method itself, and passes on its exceptions unchanged. */
        Object proceed() throws Throwable;
    }
}
