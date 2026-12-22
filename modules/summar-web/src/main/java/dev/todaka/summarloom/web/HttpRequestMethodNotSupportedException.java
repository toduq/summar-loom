package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.HttpStatus;
import dev.todaka.summarloom.http.HttpHeaders;

/** The path exists, but not for the request method. */
public final class HttpRequestMethodNotSupportedException extends RequestException {

    HttpRequestMethodNotSupportedException(String allow) {
        super(HttpStatus.METHOD_NOT_ALLOWED, "Request method is not supported", null);
        getHeaders().set(HttpHeaders.ALLOW, allow);
    }
}
