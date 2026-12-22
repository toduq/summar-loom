package dev.todaka.summarloom.http.server;

import dev.todaka.summarloom.http.HttpHeaders;
import dev.todaka.summarloom.http.HttpMethod;
import dev.todaka.summarloom.http.HttpStatus;
import dev.todaka.summarloom.http.HttpStatusCode;
import dev.todaka.summarloom.http.codec.Http1Codec;
import dev.todaka.summarloom.http.codec.RequestHead;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/** Buffers the response and chooses how the length of the body is conveyed. */
final class ServerResponse implements HttpServerResponse {

    private static final int BUFFER_SIZE = 8 * 1024;
    private static final byte[] CRLF = {'\r', '\n'};
    private static final byte[] LAST_CHUNK = "0\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1);

    private enum Framing { NONE, FIXED, CHUNKED, UNTIL_CLOSE }

    private final OutputStream socket;
    private final Http1ConnectionState state;
    private final boolean http11;
    private final boolean headRequest;
    private final HttpHeaders headers = new HttpHeaders();
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream(512);
    private final OutputStream output = new Output();

    private HttpStatusCode status = HttpStatus.OK;
    private Framing framing;
    private long remaining;
    private boolean mustClose;

    ServerResponse(OutputStream socket, Http1ConnectionState state, RequestHead request) {
        this.socket = socket;
        this.state = state;
        this.http11 = request == null || request.http11();
        this.headRequest = request != null && request.method() == HttpMethod.HEAD;
    }

    @Override
    public HttpStatusCode getStatus() {
        return status;
    }

    @Override
    public void setStatus(HttpStatusCode status) {
        if (status.value() < 200) {
            throw new IllegalArgumentException("Not a final status: " + status.value());
        }
        this.status = status;
    }

    @Override
    public HttpHeaders getHeaders() {
        return headers;
    }

    @Override
    public OutputStream getOutputStream() {
        return output;
    }

    @Override
    public boolean isCommitted() {
        return framing != null;
    }

    @Override
    public void reset() {
        if (isCommitted()) {
            throw new IllegalStateException("The response is already committed");
        }
        status = HttpStatus.OK;
        headers.clear();
        buffer.reset();
    }

    /** Sends whatever is left. Returns whether the framing allows the connection to be kept. */
    boolean complete() throws IOException {
        if (!isCommitted()) {
            commit(true);
        } else {
            flushBuffer();
            if (framing == Framing.CHUNKED) {
                send(LAST_CHUNK, 0, LAST_CHUNK.length);
            }
        }
        if (framing == Framing.FIXED && remaining > 0) {
            throw new IllegalStateException("The handler wrote less than the declared Content-Length");
        }
        state.completeResponse();
        return !mustClose;
    }

    /** Sends the head together with the buffered part of the body. */
    private void commit(boolean finished) throws IOException {
        boolean bodyForbidden = status.value() == 204 || status.value() == 304;
        mustClose = Http1Codec.hasOption(headers, HttpHeaders.CONNECTION, "close");
        headers.remove(HttpHeaders.TRANSFER_ENCODING);
        String declared = headers.getFirst(HttpHeaders.CONTENT_LENGTH);
        Framing chosen;
        if (bodyForbidden) {
            headers.remove(HttpHeaders.CONTENT_LENGTH);
            chosen = Framing.NONE;
        } else if (declared != null) {
            remaining = Long.parseLong(declared);
            chosen = headRequest ? Framing.NONE : Framing.FIXED;
        } else if (finished) {
            remaining = buffer.size();
            headers.setContentLength(remaining);
            chosen = headRequest ? Framing.NONE : Framing.FIXED;
        } else if (http11) {
            headers.set(HttpHeaders.TRANSFER_ENCODING, "chunked");
            chosen = headRequest ? Framing.NONE : Framing.CHUNKED;
        } else {
            mustClose = true;
            chosen = headRequest ? Framing.NONE : Framing.UNTIL_CLOSE;
        }
        if (mustClose || state.willClose()) {
            mustClose = true;
            headers.set(HttpHeaders.CONNECTION, "close");
        }
        headers.set(HttpHeaders.DATE, DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(ZoneOffset.UTC)));
        byte[] head = Http1Codec.encodeResponseHead(status, headers);

        state.commitResponse();
        framing = chosen;
        byte[] body = buffer.toByteArray();
        buffer.reset();
        var message = new ByteArrayOutputStream(head.length + body.length + 16);
        message.write(head);
        appendBody(message, body, 0, body.length);
        send(message.toByteArray(), 0, message.size());
    }

    private void appendBody(OutputStream target, byte[] bytes, int offset, int length) throws IOException {
        if (length == 0 || framing == Framing.NONE) {
            return;
        }
        if (framing == Framing.FIXED) {
            if (length > remaining) {
                throw new IOException("The handler wrote more than the declared Content-Length");
            }
            remaining -= length;
        }
        if (framing == Framing.CHUNKED) {
            target.write((Integer.toHexString(length) + "\r\n").getBytes(StandardCharsets.ISO_8859_1));
            target.write(bytes, offset, length);
            target.write(CRLF);
        } else {
            target.write(bytes, offset, length);
        }
    }

    private void flushBuffer() throws IOException {
        if (!isCommitted()) {
            commit(false);
        } else if (buffer.size() > 0) {
            byte[] body = buffer.toByteArray();
            buffer.reset();
            var message = new ByteArrayOutputStream(body.length + 16);
            appendBody(message, body, 0, body.length);
            send(message.toByteArray(), 0, message.size());
        }
    }

    private void send(byte[] bytes, int offset, int length) throws IOException {
        try {
            socket.write(bytes, offset, length);
        } catch (IOException e) {
            throw new ClientDisconnectedException(e);
        }
    }

    private final class Output extends OutputStream {
        @Override
        public void write(int b) throws IOException {
            write(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            java.util.Objects.checkFromIndexSize(offset, length, bytes.length);
            while (length > 0) {
                if (buffer.size() == BUFFER_SIZE) {
                    flushBuffer();
                }
                int count = Math.min(length, BUFFER_SIZE - buffer.size());
                buffer.write(bytes, offset, count);
                offset += count;
                length -= count;
            }
        }

        @Override
        public void flush() throws IOException {
            flushBuffer();
        }

        @Override
        public void close() {
            // The server completes the response after the handler returns
        }
    }
}
