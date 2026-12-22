package dev.todaka.summarloom.mysql;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Reads the payload of one packet. Every access is checked against its end, and reports a
 * {@link MalformedPacketException} if the packet is too short.
 */
final class PacketReader {

    /** The server has violated the protocol, so nothing it sends can be trusted anymore. */
    static final class MalformedPacketException extends IOException {
        MalformedPacketException(String message) {
            super(message);
        }
    }

    private final byte[] payload;
    private int position;

    PacketReader(byte[] payload) {
        this.payload = payload;
    }

    int remaining() {
        return payload.length - position;
    }

    PacketReader skip(long count) throws MalformedPacketException {
        if (count < 0 || count > remaining()) {
            throw new MalformedPacketException("A packet of the server is too short");
        }
        position += (int) count;
        return this;
    }

    /** Reads an unsigned integer with the given number of bytes. With 8 bytes, it may appear negative. */
    long integer(int length) throws MalformedPacketException {
        int start = position;
        skip(length);
        long value = 0;
        for (int i = 0; i < length; i++) {
            value |= (payload[start + i] & 0xffL) << 8 * i;
        }
        return value;
    }

    /** Whether a value of the text format is NULL. */
    boolean isNullMarker() {
        return position < payload.length && payload[position] == (byte) 0xfb;
    }

    /** Reads an integer of variable length. */
    long prefixedInteger() throws MalformedPacketException {
        int first = (int) integer(1);
        return switch (first) {
            case 0xfc -> integer(2);
            case 0xfd -> integer(3);
            case 0xfe -> integer(8);
            case 0xfb, 0xff -> throw new MalformedPacketException("Invalid length");
            default -> first;
        };
    }

    byte[] bytes(int length) throws MalformedPacketException {
        int start = position;
        skip(length);
        return Arrays.copyOfRange(payload, start, position);
    }

    byte[] rest() throws MalformedPacketException {
        return bytes(remaining());
    }

    /** Reads bytes preceded by their number. */
    byte[] prefixed() throws MalformedPacketException {
        long length = prefixedInteger();
        if (length < 0 || length > remaining()) {
            throw new MalformedPacketException("A length exceeds the packet");
        }
        return bytes((int) length);
    }

    String prefixedText() throws MalformedPacketException {
        return new String(prefixed(), StandardCharsets.UTF_8);
    }

    /** Reads text up to the next NUL, or up to the end if there is none. */
    String nullTerminated() throws MalformedPacketException {
        int start = position;
        while (position < payload.length && payload[position] != 0) {
            position++;
        }
        var text = new String(payload, start, position - start, StandardCharsets.UTF_8);
        if (position < payload.length) {
            position++;
        }
        return text;
    }
}
