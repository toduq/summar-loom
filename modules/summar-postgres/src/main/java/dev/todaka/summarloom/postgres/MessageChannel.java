package dev.todaka.summarloom.postgres;

import dev.todaka.summarloom.core.SocketConnection;
import java.io.EOFException;
import java.io.IOException;
import java.util.Arrays;

/** Splits the stream into messages. */
final class MessageChannel {

    /** A message without its type and length. */
    record Message(char type, byte[] body) {}

    private static final int INITIAL_BUFFER = 8 * 1024;

    private final SocketConnection connection;
    private final int maxSize;

    MessageChannel(SocketConnection connection, int maxSize) {
        this.connection = connection;
        this.maxSize = maxSize;
    }

    void write(MessageWriter messages) throws IOException {
        connection.output().write(messages.toByteArray());
    }

    /** Reads the answer to the question whether the server supports TLS, which is not a message. */
    char readByte() throws IOException {
        return (char) readFully(1)[0];
    }

    Message read() throws IOException {
        var header = new MessageReader(readFully(5));
        char type = (char) header.uint8();
        int length = header.int32() - 4;
        if (length < 0) {
            throw new MalformedMessageException("Invalid length of a message. Is this a PostgreSQL server?");
        }
        if (length > maxSize) {
            throw new MalformedMessageException("A message exceeds maxMessageSize, which is " + maxSize + " bytes");
        }
        return new Message(type, readFully(length));
    }

    private byte[] readFully(int length) throws IOException {
        // Grows with the data that has really arrived, and not on the word of the server
        var buffer = new byte[Math.min(length, INITIAL_BUFFER)];
        int position = 0;
        while (position < length) {
            if (position == buffer.length) {
                buffer = Arrays.copyOf(buffer, (int) Math.min(length, buffer.length * 2L));
            }
            int read = connection.reader().read(buffer, position, buffer.length - position);
            if (read < 0) {
                throw new EOFException("The server has closed the connection");
            }
            position += read;
        }
        return buffer;
    }
}
