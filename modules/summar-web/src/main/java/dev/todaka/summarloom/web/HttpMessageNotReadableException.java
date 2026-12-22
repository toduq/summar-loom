package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.HttpStatus;

/** The request body is missing or malformed. */
public final class HttpMessageNotReadableException extends RequestException {

    HttpMessageNotReadableException(String message, Throwable cause) {
        super(HttpStatus.BAD_REQUEST, message, cause);
    }
}
