package dev.todaka.summarloom.postgres;

import java.io.IOException;

/** The server has violated the protocol. */
final class MalformedMessageException extends IOException {
    MalformedMessageException(String message) {
        super(message);
    }
}
