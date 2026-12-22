package dev.todaka.summarloom.http.codec;

import dev.todaka.summarloom.core.ByteReader;
import java.io.IOException;
import java.io.InputStream;

/** A body whose length was declared by Content-Length. */
final class FixedLengthInput extends InputStream {

    private final ByteReader reader;
    private final long maxBytes;
    private long remaining;

    FixedLengthInput(ByteReader reader, long length, long maxBytes) {
        this.reader = reader;
        this.remaining = length;
        this.maxBytes = maxBytes;
    }

    @Override
    public int read() throws IOException {
        byte[] single = new byte[1];
        return read(single, 0, 1) < 0 ? -1 : single[0] & 0xff;
    }

    @Override
    public int read(byte[] target, int offset, int length) throws IOException {
        if (remaining == 0) {
            return -1;
        }
        if (remaining > maxBytes) {
            throw Http1Codec.tooLarge(maxBytes);
        }
        int count = reader.read(target, offset, (int) Math.min(length, remaining));
        if (count < 0) {
            throw Http1Codec.badRequest("Connection closed in the middle of the body");
        }
        remaining -= count;
        return count;
    }
}
