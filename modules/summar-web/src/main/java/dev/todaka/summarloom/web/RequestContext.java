package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.server.HttpServerRequest;
import dev.todaka.summarloom.http.server.HttpServerResponse;
import java.util.Map;

/**
 * Everything a method argument can be taken from.
 *
 * @param exception the exception to handle, or null while calling a controller method
 */
record RequestContext(HttpServerRequest request, HttpServerResponse response, Map<String, String> pathVariables,
        Throwable exception) {
}
