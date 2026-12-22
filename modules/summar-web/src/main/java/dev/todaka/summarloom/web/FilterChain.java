package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.server.HttpServerRequest;
import dev.todaka.summarloom.http.server.HttpServerResponse;

/** The remaining filters, followed by the controller. */
@FunctionalInterface
public interface FilterChain {
    void doFilter(HttpServerRequest request, HttpServerResponse response) throws Exception;
}
