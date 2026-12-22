package dev.todaka.summarloom.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.time.Duration;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * A blocking socket on which reads always have a timeout and writes can be cut off.
 *
 * <p>The JDK has no write timeout for sockets, so the owner must call {@link #abortIfOverdue()}
 * periodically from another thread, except for connections created with {@link #open}.
 */
public final class SocketConnection implements AutoCloseable {

    private static final int BUFFER_SIZE = 8 * 1024;
    private static final int MAX_WRITE = 16 * 1024;

    private final Socket raw;
    private final Duration writeTimeout;
    private final ByteReader reader = new ByteReader(this::readSocket, BUFFER_SIZE);
    private final OutputStream output = new TimedOutput();

    private Socket socket;
    private InputStream in;
    private OutputStream out;
    private Deadline readDeadline;
    private Duration readTimeout = Duration.ofSeconds(30);
    private volatile Deadline abortDeadline;

    public SocketConnection(Socket socket, Duration writeTimeout) throws IOException {
        this.raw = socket;
        this.writeTimeout = writeTimeout;
        use(socket);
    }

    /**
     * Connects to the first address of the host that accepts the connection. Blocked writes are cut
     * off without any help of the caller.
     */
    public static SocketConnection open(String host, int port, Deadline deadline, Duration writeTimeout)
            throws IOException {
        IOException failure = null;
        for (InetAddress address : InetAddress.getAllByName(host)) {
            if (failure != null && deadline.isExpired()) {
                break;
            }
            var socket = new Socket();
            try {
                socket.connect(new InetSocketAddress(address, port), toMillis(deadline.remaining()));
                socket.setTcpNoDelay(true);
                socket.setKeepAlive(true);
                var connection = new SocketConnection(socket, writeTimeout);
                Watchdog.add(connection);
                return connection;
            } catch (IOException e) {
                socket.close();
                failure = e;
            }
        }
        throw failure;
    }

    private void use(Socket socket) throws IOException {
        this.socket = socket;
        this.in = socket.getInputStream();
        this.out = socket.getOutputStream();
    }

    /** Performs a TLS handshake as the server. Must be called before anything is read. */
    public void startServerTls(SSLSocketFactory factory, Duration timeout) throws IOException {
        abortDeadline = Deadline.after(timeout);
        try {
            var tls = (SSLSocket) factory.createSocket(raw, null, raw.getPort(), true);
            tls.setUseClientMode(false);
            tls.setSoTimeout(toMillis(timeout));
            tls.startHandshake();
            use(tls);
        } finally {
            abortDeadline = null;
        }
    }

    /**
     * Performs a TLS handshake as the client. Fails if the server has sent unencrypted data that was
     * not read yet, because an attacker could have inserted it.
     *
     * @param host the name of the server
     * @param verifyHost whether the certificate must be valid for the host
     */
    public void startClientTls(SSLSocketFactory factory, String host, boolean verifyHost, Duration timeout)
            throws IOException {
        if (reader.hasBuffered()) {
            throw new IOException("Unexpected data before the TLS handshake");
        }
        abortDeadline = Deadline.after(timeout);
        try {
            var tls = (SSLSocket) factory.createSocket(raw, host, raw.getPort(), true);
            tls.setUseClientMode(true);
            if (verifyHost) {
                var parameters = tls.getSSLParameters();
                parameters.setEndpointIdentificationAlgorithm("HTTPS");
                tls.setSSLParameters(parameters);
            }
            tls.setSoTimeout(toMillis(timeout));
            tls.startHandshake();
            use(tls);
        } finally {
            abortDeadline = null;
        }
    }

    public ByteReader reader() {
        return reader;
    }

    public OutputStream output() {
        return output;
    }

    public Socket socket() {
        return socket;
    }

    /** Requires all following reads to finish by the deadline. */
    public void readBy(Deadline deadline) {
        this.readDeadline = deadline;
    }

    /** Applies the timeout to each following read separately. */
    public void readTimeout(Duration timeout) {
        this.readDeadline = null;
        this.readTimeout = timeout;
    }

    private int readSocket(byte[] buffer, int offset, int length) throws IOException {
        Duration timeout = readDeadline == null ? readTimeout : readDeadline.remaining();
        if (timeout.isZero()) {
            throw new SocketTimeoutException("Read deadline exceeded");
        }
        socket.setSoTimeout(toMillis(timeout));
        // With TLS, reading can also write, for example to answer a key update, and that has no timeout
        abortDeadline = Deadline.after(timeout.plus(writeTimeout));
        try {
            return in.read(buffer, offset, length);
        } finally {
            abortDeadline = null;
        }
    }

    private static int toMillis(Duration duration) {
        // 0 would mean "no timeout"
        return Math.clamp(duration.toMillis(), 1, Integer.MAX_VALUE);
    }

    /** Closes the socket if an operation on it has been blocked for too long. */
    public void abortIfOverdue() {
        Deadline deadline = abortDeadline;
        if (deadline != null && deadline.isExpired()) {
            abort();
        }
    }

    /** Closes the socket immediately, unblocking any thread that is using it. */
    public void abort() {
        Watchdog.remove(this);
        try {
            // Closing the TLS layer could wait for the blocked writer, so close the raw socket
            raw.close();
        } catch (IOException _) {
            // Nothing left to release
        }
    }

    @Override
    public void close() {
        abortDeadline = Deadline.after(writeTimeout);
        try {
            socket.close();
        } catch (IOException _) {
            // The peer is gone; the raw socket is released below
        } finally {
            abortDeadline = null;
            abort();
        }
    }

    private final class TimedOutput extends OutputStream {
        @Override
        public void write(int b) throws IOException {
            write(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            // Bounded writes, so that the timeout measures progress and not the total size
            for (int end = offset + length; offset < end; ) {
                int count = Math.min(MAX_WRITE, end - offset);
                abortDeadline = Deadline.after(writeTimeout);
                try {
                    out.write(bytes, offset, count);
                } finally {
                    abortDeadline = null;
                }
                offset += count;
            }
        }
    }
}
