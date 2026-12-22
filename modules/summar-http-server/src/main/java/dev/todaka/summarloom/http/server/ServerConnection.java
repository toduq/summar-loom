package dev.todaka.summarloom.http.server;

import dev.todaka.summarloom.core.Deadline;
import dev.todaka.summarloom.core.SocketConnection;
import dev.todaka.summarloom.http.HttpHeaders;
import dev.todaka.summarloom.http.HttpProtocolException;
import dev.todaka.summarloom.http.HttpStatus;
import dev.todaka.summarloom.http.codec.Http1Codec;
import dev.todaka.summarloom.http.codec.RequestHead;
import dev.todaka.summarloom.logging.MDC;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** Serves the requests of one connection, one after the other. */
final class ServerConnection implements Runnable {

    private static final System.Logger LOG = System.getLogger(HttpServer.class.getName());
    private static final byte[] CONTINUE = "HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1);

    /** How much of an unread body is discarded in order to keep the connection. */
    private static final long MAX_DISCARD = 256 * 1024;

    private static final Duration MAX_LINGER = Duration.ofSeconds(1);

    private final HttpServer.Builder config;
    private final HttpHandler handler;
    private final SocketConnection connection;
    private final Http1ConnectionState state = new Http1ConnectionState();
    private volatile Thread thread;

    ServerConnection(Socket socket, HttpServer.Builder config, HttpHandler handler) throws IOException {
        this.config = config;
        this.handler = handler;
        this.connection = new SocketConnection(socket, config.writeTimeout);
    }

    @Override
    public void run() {
        thread = Thread.currentThread();
        try (connection) {
            if (config.sslContext != null) {
                connection.startServerTls(config.sslContext.getSocketFactory(), config.headerTimeout);
            }
            while (serveRequest()) {
                // Continue with the next request
            }
        } catch (IOException e) {
            LOG.log(System.Logger.Level.DEBUG, "Connection ended", e);
        } catch (RuntimeException | Error e) {
            // After termination by shutdown, the state machine refuses whatever the handler still does
            boolean terminated = state.phase() == Http1ConnectionState.Phase.CLOSED;
            LOG.log(terminated ? System.Logger.Level.DEBUG : System.Logger.Level.ERROR,
                    "Unexpected failure in a connection", e);
        } finally {
            state.abort();
        }
    }

    /** Returns whether the connection can carry another request. */
    private boolean serveRequest() throws IOException {
        connection.readTimeout(config.keepAliveTimeout);
        try {
            if (!connection.reader().awaitData()) {
                return false;
            }
        } catch (SocketTimeoutException _) {
            return false;
        }

        // One deadline for the whole head, so that a client cannot hold it open byte by byte
        connection.readBy(Deadline.after(config.headerTimeout));
        RequestHead head;
        InputStream rawBody;
        try {
            head = Http1Codec.readRequestHead(connection.reader(), config.maxHeaderSize);
            rawBody = Http1Codec.openRequestBody(head, connection.reader(), config.maxBodySize);
        } catch (HttpProtocolException e) {
            if (state.receive(Http1ConnectionState.Body.NO_BODY, false)) {
                var response = new ServerResponse(connection.output(), state, null);
                respondWithError(response, e.getStatus());
                response.complete();
                linger();
            }
            return false;
        }
        connection.readTimeout(config.readTimeout);

        boolean expectsContinue = head.http11() && Http1Codec.hasOption(head.headers(), HttpHeaders.EXPECT, "100-continue");
        var bodyState = rawBody == null ? Http1ConnectionState.Body.NO_BODY
                : expectsContinue ? Http1ConnectionState.Body.AWAITING
                : Http1ConnectionState.Body.UNREAD;
        if (!state.receive(bodyState, Http1Codec.isPersistent(head))) {
            return false;
        }

        InputStream body = rawBody == null ? InputStream.nullInputStream() : new RequestBody(rawBody);
        var socket = connection.socket();
        var request = new ServerRequest(head, body, (InetSocketAddress) socket.getRemoteSocketAddress(),
                config.sslContext != null);
        var response = new ServerResponse(connection.output(), state, head);
        handle(request, response);
        // The handler may have left it set, which would make the next read fail
        Thread.interrupted();
        if (!response.complete() || !discardRest(body)) {
            linger();
            return false;
        }
        return state.finishExchange();
    }

    private void handle(ServerRequest request, ServerResponse response) throws IOException {
        try {
            handler.handle(request, response);
        } catch (ClientDisconnectedException e) {
            throw e;
        } catch (Throwable e) {
            if (state.phase() == Http1ConnectionState.Phase.CLOSED) {
                throw new IOException("Terminated by shutdown", e);
            }
            HttpStatus status = e instanceof HttpProtocolException protocol
                    ? protocol.getStatus() : HttpStatus.INTERNAL_SERVER_ERROR;
            if (status == HttpStatus.INTERNAL_SERVER_ERROR) {
                LOG.log(System.Logger.Level.ERROR, "Request handler failed", e);
            }
            if (response.isCommitted()) {
                // Cutting the connection is the only way left to tell the client that something is missing
                throw new IOException("Handler failed after the response was committed", e);
            }
            respondWithError(response, status);
        } finally {
            // The thread also serves the next request, which must not be logged with attributes of this one
            MDC.clear();
        }
    }

    private static void respondWithError(ServerResponse response, HttpStatus status) throws IOException {
        response.reset();
        response.setStatus(status);
        response.setHeader(HttpHeaders.CONTENT_TYPE, "text/plain;charset=UTF-8");
        response.getOutputStream().write(status.getReasonPhrase().getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Gives the client a chance to read the response before the connection is closed. Closing with
     * unread input would reset the connection and could destroy the response on its way.
     */
    private void linger() throws IOException {
        if (config.sslContext == null) {
            connection.socket().shutdownOutput();
            connection.readBy(Deadline.after(MAX_LINGER));
            discard(connection.reader()::read, Long.MAX_VALUE);
        }
    }

    private boolean discardRest(InputStream body) {
        return state.body() != Http1ConnectionState.Body.UNREAD || discard(body::read, MAX_DISCARD);
    }

    @FunctionalInterface
    private interface Reads {
        int read(byte[] buffer, int offset, int length) throws IOException;
    }

    /** Reads to the end. Returns false if that takes too much data or fails. */
    private static boolean discard(Reads input, long maxBytes) {
        byte[] buffer = new byte[8 * 1024];
        long total = 0;
        try {
            while (total <= maxBytes) {
                int count = input.read(buffer, 0, buffer.length);
                if (count < 0) {
                    return true;
                }
                total += count;
            }
        } catch (IOException _) {
            // The connection cannot be reused
        }
        return false;
    }

    /** Begins a graceful shutdown: closes the connection now if idle, else after the current request. */
    void drain() {
        if (state.drain()) {
            connection.abort();
        }
    }

    /** Ends the connection and interrupts the handler. */
    void terminate() {
        state.abort();
        connection.abort();
        Thread running = thread;
        if (running != null) {
            running.interrupt();
        }
    }

    void abortIfOverdue() {
        connection.abortIfOverdue();
    }

    /** Reports the progress of reading to the state machine and translates I/O errors. */
    private final class RequestBody extends InputStream {

        private final InputStream input;

        RequestBody(InputStream input) {
            this.input = input;
        }

        @Override
        public int read() throws IOException {
            byte[] single = new byte[1];
            return read(single, 0, 1) < 0 ? -1 : single[0] & 0xff;
        }

        @Override
        public int read(byte[] target, int offset, int length) throws IOException {
            if (state.body() == Http1ConnectionState.Body.CONSUMED) {
                return -1;
            }
            if (state.body() == Http1ConnectionState.Body.AWAITING) {
                if (state.response() != Http1ConnectionState.Response.NOT_STARTED) {
                    throw new IOException("The body was never requested from the client");
                }
                state.sendContinue();
                try {
                    connection.output().write(CONTINUE);
                } catch (IOException e) {
                    throw new ClientDisconnectedException(e);
                }
            }
            int count;
            try {
                count = input.read(target, offset, length);
            } catch (HttpProtocolException e) {
                throw e;
            } catch (SocketTimeoutException _) {
                throw new HttpProtocolException(HttpStatus.REQUEST_TIMEOUT, "Timed out while reading the body");
            } catch (IOException e) {
                throw new ClientDisconnectedException(e);
            }
            if (count < 0) {
                state.consumeBody();
            }
            return count;
        }
    }
}
