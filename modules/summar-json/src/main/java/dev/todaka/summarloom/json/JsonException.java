package dev.todaka.summarloom.json;

/** Thrown when JSON is malformed or does not match the requested type. */
public class JsonException extends RuntimeException {

    public JsonException(String message) {
        super(message);
    }

    public JsonException(String message, Throwable cause) {
        super(message, cause);
    }
}
