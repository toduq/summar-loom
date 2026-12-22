package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.HttpStatus;

/** A required parameter, header, or cookie is absent. */
public final class MissingRequestValueException extends RequestException {

    MissingRequestValueException(String description) {
        super(HttpStatus.BAD_REQUEST, "Required " + description + " is not present", null);
    }
}
