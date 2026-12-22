package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.HttpStatus;

/** No controller method is mapped to the path. */
public final class NoResourceFoundException extends RequestException {

    NoResourceFoundException() {
        super(HttpStatus.NOT_FOUND, "No handler for the path", null);
    }
}
