package dev.todaka.summarloom.mysql;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Builds the payload of one packet. */
final class PacketWriter {

    private byte[] buffer = new byte[128];
    private int size;

    private void reserve(int count) {
        // Fails instead of overflowing; the limit of the server is far lower
        int required = Math.addExact(size, count);
        if (required > buffer.length) {
            buffer = Arrays.copyOf(buffer, (int) Math.min(Integer.MAX_VALUE - 8, Math.max(required, buffer.length * 2L)));
        }
    }

    /** Appends an integer with the given number of bytes, the lowest first. */
    PacketWriter integer(long value, int length) {
        reserve(length);
        for (int i = 0; i < length; i++) {
            buffer[size++] = (byte) (value >>> 8 * i);
        }
        return this;
    }

    PacketWriter bytes(byte[] bytes) {
        reserve(bytes.length);
        System.arraycopy(bytes, 0, buffer, size, bytes.length);
        size += bytes.length;
        return this;
    }

    PacketWriter nullTerminated(String text) {
        if (text.indexOf(0) >= 0) {
            throw new IllegalArgumentException("Names and passwords must not contain NUL");
        }
        return bytes(text.getBytes(StandardCharsets.UTF_8)).integer(0, 1);
    }

    /** Appends bytes preceded by their number. */
    PacketWriter prefixed(byte[] bytes) {
        int length = bytes.length;
        if (length < 0xfb) {
            integer(length, 1);
        } else if (length <= 0xffff) {
            integer(0xfc, 1).integer(length, 2);
        } else if (length <= 0xffffff) {
            integer(0xfd, 1).integer(length, 3);
        } else {
            integer(0xfe, 1).integer(length, 8);
        }
        return bytes(bytes);
    }

    byte[] toByteArray() {
        return Arrays.copyOf(buffer, size);
    }
}
