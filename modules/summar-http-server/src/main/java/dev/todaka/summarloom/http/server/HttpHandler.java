package dev.todaka.summarloom.http.server;

/** Handles requests. Called concurrently, each time on the virtual thread of the connection. */
@FunctionalInterface
public interface HttpHandler {

    /**
     * Handles one request. The response is completed when this method returns. If it throws, the
     * client receives an error, or the connection is cut if the response has already started.
     */
    void handle(HttpServerRequest request, HttpServerResponse response) throws Exception;
}
