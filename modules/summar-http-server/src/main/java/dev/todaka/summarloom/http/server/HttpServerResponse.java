package dev.todaka.summarloom.http.server;

import dev.todaka.summarloom.http.HttpHeaders;
import dev.todaka.summarloom.http.HttpStatusCode;
import dev.todaka.summarloom.http.ResponseCookie;
import java.io.OutputStream;

/**
 * The response to a request.
 *
 * <p>Small bodies are buffered and sent with their length. Once the buffer overflows or is flushed,
 * the response is committed: the status and the headers have been sent and can no longer change.
 */
public interface HttpServerResponse {

    HttpStatusCode getStatus();

    void setStatus(HttpStatusCode status);

    default void setStatus(int status) {
        setStatus(HttpStatusCode.valueOf(status));
    }

    /** Returns the headers, which can be modified until the response is committed. */
    HttpHeaders getHeaders();

    default void setHeader(String name, String value) {
        getHeaders().set(name, value);
    }

    default void addHeader(String name, String value) {
        getHeaders().add(name, value);
    }

    default void addCookie(ResponseCookie cookie) {
        getHeaders().add(HttpHeaders.SET_COOKIE, cookie.toString());
    }

    OutputStream getOutputStream();

    boolean isCommitted();

    /**
     * Clears the status, the headers, and the buffered body.
     *
     * @throws IllegalStateException if the response is already committed
     */
    void reset();
}
