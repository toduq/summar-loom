package dev.todaka.summarloom.http.codec;

import dev.todaka.summarloom.core.ByteReader;
import java.io.IOException;
import java.io.InputStream;

/** A body with chunked transfer encoding. Extensions and trailers are discarded. */
final class ChunkedInput extends InputStream {

    private static final int MAX_LINE = 1024;
    private static final int MAX_TRAILERS = 100;

    private final ByteReader reader;
    private final long maxBytes;
    private long total;
    private long chunkRemaining;
    private boolean started;
    private boolean finished;
    private IOException failure;

    ChunkedInput(ByteReader reader, long maxBytes) {
        this.reader = reader;
        this.maxBytes = maxBytes;
    }

    @Override
    public int read() throws IOException {
        byte[] single = new byte[1];
        return read(single, 0, 1) < 0 ? -1 : single[0] & 0xff;
    }

    @Override
    public int read(byte[] target, int offset, int length) throws IOException {
        if (failure != null) {
            // The position in the stream is unknown, so nothing after a failure can be trusted
            throw failure;
        }
        if (finished) {
            return -1;
        }
        if (length == 0) {
            return 0;
        }
        try {
            return readChunk(target, offset, length);
        } catch (ByteReader.LimitExceededException | ByteReader.MalformedLineException _) {
            failure = Http1Codec.badRequest("Malformed chunk");
        } catch (IOException e) {
            failure = e;
        }
        throw failure;
    }

    private int readChunk(byte[] target, int offset, int length) throws IOException {
        if (chunkRemaining == 0) {
            if (started && !line().isEmpty()) {
                throw Http1Codec.badRequest("Malformed chunk");
            }
            started = true;
            chunkRemaining = parseSize(line());
            total += chunkRemaining;
            if (total > maxBytes) {
                throw Http1Codec.tooLarge(maxBytes);
            }
            if (chunkRemaining == 0) {
                skipTrailers();
                finished = true;
                return -1;
            }
        }
        int count = reader.read(target, offset, (int) Math.min(length, chunkRemaining));
        if (count < 0) {
            throw Http1Codec.badRequest("Connection closed in the middle of the body");
        }
        chunkRemaining -= count;
        return count;
    }

    private String line() throws IOException {
        String line = reader.readLine(MAX_LINE);
        if (line == null) {
            throw Http1Codec.badRequest("Connection closed in the middle of the body");
        }
        return line;
    }

    private static long parseSize(String line) throws IOException {
        int end = line.indexOf(';');
        String size = end < 0 ? line : line.substring(0, end);
        if (!size.matches("[0-9a-fA-F]{1,15}")) {
            throw Http1Codec.badRequest("Malformed chunk size");
        }
        return Long.parseLong(size, 16);
    }

    private void skipTrailers() throws IOException {
        for (int i = 0; !line().isEmpty(); i++) {
            if (i == MAX_TRAILERS) {
                throw Http1Codec.badRequest("Too many trailers");
            }
        }
    }
}
