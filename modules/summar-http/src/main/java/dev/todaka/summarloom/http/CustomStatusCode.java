package dev.todaka.summarloom.http;

record CustomStatusCode(int value) implements HttpStatusCode {

    CustomStatusCode {
        if (value < 100 || value > 999) {
            throw new IllegalArgumentException("Invalid status code: " + value);
        }
    }
}
