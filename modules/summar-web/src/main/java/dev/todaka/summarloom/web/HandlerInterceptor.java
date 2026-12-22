package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.server.HttpServerRequest;
import dev.todaka.summarloom.http.server.HttpServerResponse;

/** Surrounds the calls of controller methods. Registered with {@link WebMvcConfigurer}. */
public interface HandlerInterceptor {

    /** Returns false to stop, in which case this method must have written the response. */
    default boolean preHandle(HttpServerRequest request, HttpServerResponse response, HandlerMethod handler)
            throws Exception {
        return true;
    }

    /** Called after the method has succeeded and its result has been written. */
    default void postHandle(HttpServerRequest request, HttpServerResponse response, HandlerMethod handler)
            throws Exception {
    }

    /** Always called at the end if {@link #preHandle} returned true. The exception may be null. */
    default void afterCompletion(HttpServerRequest request, HttpServerResponse response, HandlerMethod handler,
            Exception exception) throws Exception {
    }
}
