package dev.todaka.summarloom.http;

/** A response status, either a well-known {@link HttpStatus} or any other valid code. */
public sealed interface HttpStatusCode permits HttpStatus, CustomStatusCode {

    int value();

    default boolean is2xxSuccessful() {
        return value() / 100 == 2;
    }

    default boolean is3xxRedirection() {
        return value() / 100 == 3;
    }

    default boolean is4xxClientError() {
        return value() / 100 == 4;
    }

    default boolean is5xxServerError() {
        return value() / 100 == 5;
    }

    default boolean isError() {
        return value() >= 400;
    }

    static HttpStatusCode valueOf(int code) {
        HttpStatus status = HttpStatus.resolve(code);
        return status != null ? status : new CustomStatusCode(code);
    }
}
