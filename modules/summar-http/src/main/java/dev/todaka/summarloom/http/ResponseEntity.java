package dev.todaka.summarloom.http;

import java.net.URI;
import java.util.Optional;

/** A complete response: status, headers, and a body that may be null. */
public final class ResponseEntity<T> {

    private final HttpStatusCode status;
    private final HttpHeaders headers;
    private final T body;

    private ResponseEntity(HttpStatusCode status, HttpHeaders headers, T body) {
        this.status = status;
        this.headers = headers;
        this.body = body;
    }

    public HttpStatusCode getStatusCode() {
        return status;
    }

    public HttpHeaders getHeaders() {
        return headers;
    }

    public T getBody() {
        return body;
    }

    public static BodyBuilder status(HttpStatusCode status) {
        return new BodyBuilder(status);
    }

    public static BodyBuilder status(int status) {
        return status(HttpStatusCode.valueOf(status));
    }

    public static BodyBuilder ok() {
        return status(HttpStatus.OK);
    }

    public static <T> ResponseEntity<T> ok(T body) {
        return ok().body(body);
    }

    /** Responds with 200 and the value, or with 404 if it is empty. */
    public static <T> ResponseEntity<T> of(Optional<T> body) {
        return body.map(ResponseEntity::ok).orElseGet(() -> notFound().build());
    }

    public static BodyBuilder created(URI location) {
        return status(HttpStatus.CREATED).location(location);
    }

    public static BodyBuilder accepted() {
        return status(HttpStatus.ACCEPTED);
    }

    public static BodyBuilder noContent() {
        return status(HttpStatus.NO_CONTENT);
    }

    public static BodyBuilder badRequest() {
        return status(HttpStatus.BAD_REQUEST);
    }

    public static BodyBuilder notFound() {
        return status(HttpStatus.NOT_FOUND);
    }

    public static BodyBuilder internalServerError() {
        return status(HttpStatus.INTERNAL_SERVER_ERROR);
    }

    public static final class BodyBuilder {

        private final HttpStatusCode status;
        private final HttpHeaders headers = new HttpHeaders();

        private BodyBuilder(HttpStatusCode status) {
            this.status = status;
        }

        public BodyBuilder header(String name, String... values) {
            for (String value : values) {
                headers.add(name, value);
            }
            return this;
        }

        public BodyBuilder headers(HttpHeaders headers) {
            this.headers.putAll(headers);
            return this;
        }

        public BodyBuilder contentType(MediaType type) {
            headers.setContentType(type);
            return this;
        }

        public BodyBuilder location(URI location) {
            headers.setLocation(location);
            return this;
        }

        public BodyBuilder eTag(String tag) {
            headers.set(HttpHeaders.ETAG, tag.startsWith("\"") || tag.startsWith("W/\"") ? tag : '"' + tag + '"');
            return this;
        }

        public <T> ResponseEntity<T> body(T body) {
            return new ResponseEntity<>(status, headers, body);
        }

        public <T> ResponseEntity<T> build() {
            return body(null);
        }
    }
}
