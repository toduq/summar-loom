package dev.todaka.summarloom.http.server;

import java.io.IOException;

/** The response cannot be delivered because the client is gone or too slow. */
public final class ClientDisconnectedException extends IOException {

    ClientDisconnectedException(IOException cause) {
        super("Client disconnected", cause);
    }
}
