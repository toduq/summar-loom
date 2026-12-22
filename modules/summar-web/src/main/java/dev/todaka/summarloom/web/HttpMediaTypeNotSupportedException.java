package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.HttpStatus;

/** The content type of the request is not supported. */
public final class HttpMediaTypeNotSupportedException extends RequestException {

    HttpMediaTypeNotSupportedException() {
        super(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Content type is not supported", null);
    }
}
