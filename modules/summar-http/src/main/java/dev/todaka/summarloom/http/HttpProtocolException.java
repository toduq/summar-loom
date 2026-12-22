package dev.todaka.summarloom.http;

import java.io.IOException;

/** The peer violated the protocol or a limit. Carries the status with which a server should respond. */
public final class HttpProtocolException extends IOException {

    private final HttpStatus status;

    public HttpProtocolException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
