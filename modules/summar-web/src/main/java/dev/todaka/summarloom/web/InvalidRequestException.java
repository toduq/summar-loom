package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.HttpProtocolException;

/** The request is malformed, too large, or was not received in time. The status tells which. */
public final class InvalidRequestException extends RequestException {

    InvalidRequestException(HttpProtocolException e) {
        // Not kept as the cause, so that exception handlers for IOException do not apply
        super(e.getStatus(), e.getMessage(), null);
    }
}
