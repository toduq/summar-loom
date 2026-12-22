package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.server.HttpServerRequest;
import dev.todaka.summarloom.http.server.HttpServerResponse;

/**
 * Processes every request before it reaches a controller, even if no controller matches. Beans of
 * this type are applied automatically, in the sequence given by {@link dev.todaka.summarloom.context.Order}.
 */
@FunctionalInterface
public interface Filter {

    /** Passes the request on by calling the chain, or responds itself. */
    void doFilter(HttpServerRequest request, HttpServerResponse response, FilterChain chain) throws Exception;
}
