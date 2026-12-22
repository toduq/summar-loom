package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.HttpHeaders;
import dev.todaka.summarloom.http.HttpStatus;

/** The framework cannot pass a request to a controller method. */
public abstract sealed class RequestException extends RuntimeException
        permits HandlerMethodValidationException, HttpMediaTypeNotAcceptableException,
                HttpMediaTypeNotSupportedException, HttpMessageNotReadableException,
                HttpRequestMethodNotSupportedException, InvalidRequestException,
                MethodArgumentNotValidException, MethodArgumentTypeMismatchException,
                MissingRequestValueException, NoResourceFoundException {

    private final HttpStatus status;
    private final HttpHeaders headers = new HttpHeaders();

    RequestException(HttpStatus status, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
    }

    public HttpStatus getStatusCode() {
        return status;
    }

    /** Returns the headers that belong to the response, such as Allow. */
    public HttpHeaders getHeaders() {
        return headers;
    }
}
