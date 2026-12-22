package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.HttpStatusCode;

/** Thrown by an application to respond with the given status. */
public class ResponseStatusException extends RuntimeException {

    private final HttpStatusCode status;

    public ResponseStatusException(HttpStatusCode status) {
        this(status, null);
    }

    public ResponseStatusException(HttpStatusCode status, String reason) {
        this(status, reason, null);
    }

    public ResponseStatusException(HttpStatusCode status, String reason, Throwable cause) {
        super(reason, cause);
        this.status = status;
    }

    public HttpStatusCode getStatusCode() {
        return status;
    }

    /** Returns the explanation, or null. */
    public String getReason() {
        return getMessage();
    }
}
