package dev.todaka.summarloom.postgres;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Reads the fields of a message or value without trusting the lengths in it. */
final class MessageReader {

    private final byte[] bytes;
    private int position;

    MessageReader(byte[] bytes) {
        this.bytes = bytes;
    }

    private void require(int count) throws MalformedMessageException {
        if (count < 0 || count > bytes.length - position) {
            throw new MalformedMessageException("A message ends unexpectedly");
        }
    }

    int remaining() {
        return bytes.length - position;
    }

    int uint8() throws MalformedMessageException {
        require(1);
        return bytes[position++] & 0xff;
    }

    int int16() throws MalformedMessageException {
        return (short) (uint8() << 8 | uint8());
    }

    int uint16() throws MalformedMessageException {
        return int16() & 0xffff;
    }

    int int32() throws MalformedMessageException {
        return uint16() << 16 | uint16();
    }

    long int64() throws MalformedMessageException {
        return (long) int32() << 32 | int32() & 0xffffffffL;
    }

    byte[] bytes(int count) throws MalformedMessageException {
        require(count);
        position += count;
        return Arrays.copyOfRange(bytes, position - count, position);
    }

    /** Reads a value preceded by its length, or null. */
    byte[] value() throws MalformedMessageException {
        int length = int32();
        return length == -1 ? null : bytes(length);
    }

    /** Reads a text that ends with NUL. */
    String string() throws MalformedMessageException {
        for (int end = position; end < bytes.length; end++) {
            if (bytes[end] == 0) {
                var text = new String(bytes, position, end - position, StandardCharsets.UTF_8);
                position = end + 1;
                return text;
            }
        }
        throw new MalformedMessageException("A text has no end");
    }

    String rest() throws MalformedMessageException {
        return new String(bytes(remaining()), StandardCharsets.UTF_8);
    }
}
