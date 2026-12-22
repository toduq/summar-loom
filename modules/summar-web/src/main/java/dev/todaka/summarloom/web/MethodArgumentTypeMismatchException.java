package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.HttpStatus;

/** A value of the request cannot be converted to the type of the parameter. */
public final class MethodArgumentTypeMismatchException extends RequestException {

    private final String name;

    MethodArgumentTypeMismatchException(String name, Throwable cause) {
        super(HttpStatus.BAD_REQUEST, "Failed to convert '" + name + "'", cause);
        this.name = name;
    }

    /** Returns the name of the parameter, header, or other value. */
    public String getName() {
        return name;
    }
}
