package dev.todaka.summarloom.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** A buffered reader for binary protocols. Nothing is read without a limit chosen by the caller. */
public final class ByteReader {

    /** Where the bytes come from. Follows the contract of {@link java.io.InputStream#read(byte[], int, int)}. */
    @FunctionalInterface
    public interface Source {
        int read(byte[] buffer, int offset, int length) throws IOException;
    }

    /** Thrown when a line exceeds the caller's limit. */
    public static final class LimitExceededException extends IOException {
        LimitExceededException(int limit) {
            super("Line exceeds " + limit + " bytes");
        }
    }

    /** Thrown when a line contains a bare CR or a bare LF. */
    public static final class MalformedLineException extends IOException {
        MalformedLineException() {
            super("Lines must be terminated by CRLF");
        }
    }

    private final Source source;
    private final byte[] buffer;
    private int position;
    private int limit;

    public ByteReader(Source source, int bufferSize) {
        this.source = source;
        this.buffer = new byte[bufferSize];
    }

    /** Tells whether bytes were received that nobody has read yet. */
    public boolean hasBuffered() {
        return position < limit;
    }

    /** Blocks until at least one byte is available. Returns false at the end of the stream. */
    public boolean awaitData() throws IOException {
        if (position < limit) {
            return true;
        }
        int read = source.read(buffer, 0, buffer.length);
        position = 0;
        limit = Math.max(read, 0);
        return read > 0;
    }

    /** Reads one byte, or returns -1 at the end of the stream. */
    public int read() throws IOException {
        return awaitData() ? buffer[position++] & 0xff : -1;
    }

    /** Reads at least one byte, or returns -1 at the end of the stream. */
    public int read(byte[] target, int offset, int length) throws IOException {
        if (length == 0) {
            return 0;
        }
        if (position == limit && length >= buffer.length) {
            return source.read(target, offset, length);
        }
        if (!awaitData()) {
            return -1;
        }
        int count = Math.min(length, limit - position);
        System.arraycopy(buffer, position, target, offset, count);
        position += count;
        return count;
    }

    /**
     * Reads a line terminated by CRLF, decoded as ISO-8859-1 and without its terminator.
     *
     * @param maxBytes the maximum length including the terminator
     * @return the line, or null if the stream ends before its first byte
     */
    public String readLine(int maxBytes) throws IOException {
        byte[] line = new byte[Math.min(maxBytes, 128)];
        int length = 0;
        while (true) {
            int b = read();
            if (b == -1) {
                if (length == 0) {
                    return null;
                }
                throw new java.io.EOFException("Stream ended in the middle of a line");
            }
            if (b == '\n') {
                throw new MalformedLineException();
            }
            if (b == '\r') {
                if (length + 2 > maxBytes) {
                    throw new LimitExceededException(maxBytes);
                }
                if (read() != '\n') {
                    throw new MalformedLineException();
                }
                return new String(line, 0, length, StandardCharsets.ISO_8859_1);
            }
            if (length + 3 > maxBytes) {
                throw new LimitExceededException(maxBytes);
            }
            if (length == line.length) {
                line = java.util.Arrays.copyOf(line, Math.min(maxBytes, length * 2));
            }
            line[length++] = (byte) b;
        }
    }
}
