package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.HttpStatus;

/** The client does not accept any content type that can be produced. */
public final class HttpMediaTypeNotAcceptableException extends RequestException {

    HttpMediaTypeNotAcceptableException() {
        super(HttpStatus.NOT_ACCEPTABLE, "No acceptable content type", null);
    }
}
