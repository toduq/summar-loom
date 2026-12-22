package dev.todaka.summarloom.postgres;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Builds a sequence of messages. */
final class MessageWriter {

    private byte[] buffer = new byte[256];
    private int length;
    private int start = -1;

    /** Begins a message, whose length {@link #end()} fills in. */
    MessageWriter begin(char type) {
        integer(type, 1);
        return beginUntyped();
    }

    /** Begins a message that has no type because it is the first one of a connection. */
    MessageWriter beginUntyped() {
        start = length;
        return integer(0, 4);
    }

    MessageWriter end() {
        int size = length - start;
        for (int i = 0; i < 4; i++) {
            buffer[start + i] = (byte) (size >>> 24 - 8 * i);
        }
        return this;
    }

    MessageWriter integer(int value, int bytes) {
        ensure(bytes);
        for (int i = bytes - 1; i >= 0; i--) {
            buffer[length++] = (byte) (value >>> 8 * i);
        }
        return this;
    }

    MessageWriter bytes(byte[] bytes) {
        ensure(bytes.length);
        System.arraycopy(bytes, 0, buffer, length, bytes.length);
        length += bytes.length;
        return this;
    }

    /** Writes a text without NUL, followed by NUL. */
    MessageWriter string(String text) {
        if (text.indexOf('\0') >= 0) {
            // The rest would be interpreted as something else
            throw new IllegalArgumentException("The text contains a NUL character");
        }
        return bytes(text.getBytes(StandardCharsets.UTF_8)).integer(0, 1);
    }

    private void ensure(int bytes) {
        if (bytes > buffer.length - length) {
            buffer = Arrays.copyOf(buffer, Math.max(Math.addExact(length, bytes),
                    (int) Math.min(buffer.length * 2L, Integer.MAX_VALUE - 8)));
        }
    }

    int length() {
        return length;
    }

    byte[] toByteArray() {
        return Arrays.copyOf(buffer, length);
    }
}
