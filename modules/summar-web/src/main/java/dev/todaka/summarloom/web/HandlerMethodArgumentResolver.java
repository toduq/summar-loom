package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.server.HttpServerRequest;
import java.lang.reflect.Parameter;

/**
 * Supplies the values of parameters that the framework does not know, such as the current user.
 * Registered with {@link WebMvcConfigurer}.
 *
 * <p>Asked for every parameter that has no annotation of this package and is not part of the
 * request itself. Without a resolver, such a parameter would be bound to the parameters of the
 * request, which the client controls.
 */
public interface HandlerMethodArgumentResolver {

    /** Tells whether to supply the parameter. Called once for each parameter at startup. */
    boolean supportsParameter(Parameter parameter);

    /** Returns the value for a request, which may be null. Exceptions are handled like those of the controller. */
    Object resolveArgument(Parameter parameter, HttpServerRequest request) throws Exception;
}
