package dev.todaka.summarloom.http.server;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;

/** An HTTP/1.1 server. Create one with {@link #builder()}. */
public final class HttpServer implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(HttpServer.class.getName());
    private static final Duration OVERDUE_CHECK_INTERVAL = Duration.ofSeconds(1);

    private final Builder config;
    private final HttpHandler handler;
    private final ServerSocket serverSocket;
    private final Semaphore permits;
    private final Set<ServerConnection> connections = ConcurrentHashMap.newKeySet();
    private final Thread acceptor;
    private final Thread watchdog;
    private volatile boolean stopping;

    private HttpServer(Builder config, HttpHandler handler) throws IOException {
        this.config = config;
        this.handler = handler;
        this.permits = new Semaphore(config.maxConnections);
        this.serverSocket = new ServerSocket();
        try {
            serverSocket.setReuseAddress(true);
            serverSocket.bind(new InetSocketAddress(config.address, config.port), config.backlog);
        } catch (IOException e) {
            serverSocket.close();
            throw new IOException("Cannot listen on port " + config.port + ": " + e.getMessage(), e);
        }
        // A platform thread, because virtual threads do not keep the JVM alive
        this.acceptor = Thread.ofPlatform().name("http-acceptor").daemon(false).unstarted(this::accept);
        this.watchdog = Thread.ofVirtual().name("http-watchdog").unstarted(this::watch);
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Returns the port the server listens on, which is useful after binding to port 0. */
    public int getPort() {
        return serverSocket.getLocalPort();
    }

    private void accept() {
        while (!stopping) {
            try {
                // Clients beyond the limit wait in the backlog of the operating system
                permits.acquire();
            } catch (InterruptedException _) {
                return;
            }
            boolean started = false;
            try {
                start(serverSocket.accept());
                started = true;
            } catch (IOException e) {
                if (stopping) {
                    return;
                }
                LOG.log(System.Logger.Level.WARNING, "Cannot accept a connection", e);
                pause();
            } finally {
                if (!started) {
                    permits.release();
                }
            }
        }
    }

    private void start(Socket socket) throws IOException {
        ServerConnection connection;
        try {
            socket.setTcpNoDelay(true);
            connection = new ServerConnection(socket, config, handler);
        } catch (IOException e) {
            socket.close();
            throw e;
        }
        connections.add(connection);
        if (stopping) {
            // stop() may have missed it
            connection.drain();
        }
        try {
            Thread.ofVirtual().name("http-connection").start(() -> {
                try {
                    connection.run();
                } finally {
                    connections.remove(connection);
                    permits.release();
                }
            });
        } catch (RuntimeException | Error e) {
            connection.terminate();
            connections.remove(connection);
            throw new IOException("Cannot start a thread", e);
        }
    }

    /** Avoids a busy loop when accepting fails repeatedly, for example without free file descriptors. */
    private static void pause() {
        try {
            Thread.sleep(100);
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        }
    }

    private void watch() {
        try {
            while (true) {
                Thread.sleep(OVERDUE_CHECK_INTERVAL);
                connections.forEach(ServerConnection::abortIfOverdue);
            }
        } catch (InterruptedException _) {
            // Stopped
        }
    }

    /**
     * Stops accepting connections, waits for requests in progress, and terminates those that take
     * longer than the timeout.
     *
     * @return whether all requests finished in time
     */
    public boolean stop(Duration timeout) {
        stopping = true;
        acceptor.interrupt();
        try {
            serverSocket.close();
        } catch (IOException e) {
            LOG.log(System.Logger.Level.WARNING, "Cannot close the server socket", e);
        }
        boolean finished = false;
        try {
            // The operating system accepts connections until the blocked call to accept() has returned
            acceptor.join();
            connections.forEach(ServerConnection::drain);
            // Every connection holds a permit until it has ended
            finished = permits.tryAcquire(config.maxConnections, timeout.toNanos(), TimeUnit.NANOSECONDS);
            if (finished) {
                permits.release(config.maxConnections);
            }
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        }
        connections.forEach(ServerConnection::terminate);
        watchdog.interrupt();
        return finished;
    }

    /** Stops immediately, terminating requests in progress. */
    @Override
    public void close() {
        stop(Duration.ZERO);
    }

    /** The settings of a server. The defaults are suitable for most applications. */
    public static final class Builder {

        InetAddress address;
        int port = 8080;
        int backlog = 128;
        int maxConnections = 8192;
        int maxHeaderSize = 8 * 1024;
        long maxBodySize = 2 * 1024 * 1024;
        Duration headerTimeout = Duration.ofSeconds(20);
        Duration readTimeout = Duration.ofSeconds(20);
        Duration writeTimeout = Duration.ofSeconds(20);
        Duration keepAliveTimeout = Duration.ofSeconds(60);
        SSLContext sslContext;

        private Builder() {}

        /** Sets the address to listen on. The default is every address of the machine. */
        public Builder address(InetAddress address) {
            this.address = address;
            return this;
        }

        /** Sets the port. Zero selects a free one. */
        public Builder port(int port) {
            this.port = port;
            return this;
        }

        /** Sets how many connections are served at once. */
        public Builder maxConnections(int maxConnections) {
            this.maxConnections = positive(maxConnections);
            return this;
        }

        /** Limits the size of the request line and the headers together, in bytes. */
        public Builder maxHeaderSize(int maxHeaderSize) {
            this.maxHeaderSize = positive(maxHeaderSize);
            return this;
        }

        /** Limits the size of request bodies, in bytes. */
        public Builder maxBodySize(long maxBodySize) {
            this.maxBodySize = maxBodySize;
            return this;
        }

        /** Sets how long a client may take for a TLS handshake or a request head. */
        public Builder headerTimeout(Duration headerTimeout) {
            this.headerTimeout = headerTimeout;
            return this;
        }

        /** Sets how long to wait for more data while reading a body. */
        public Builder readTimeout(Duration readTimeout) {
            this.readTimeout = readTimeout;
            return this;
        }

        /** Sets how long to wait for a client that does not accept more data. */
        public Builder writeTimeout(Duration writeTimeout) {
            this.writeTimeout = writeTimeout;
            return this;
        }

        /** Sets how long an idle connection is kept. */
        public Builder keepAliveTimeout(Duration keepAliveTimeout) {
            this.keepAliveTimeout = keepAliveTimeout;
            return this;
        }

        /** Enables TLS. */
        public Builder sslContext(SSLContext sslContext) {
            this.sslContext = sslContext;
            return this;
        }

        private static int positive(int value) {
            if (value <= 0) {
                throw new IllegalArgumentException("Must be positive: " + value);
            }
            return value;
        }

        /** Binds the port and starts to serve requests. */
        public HttpServer start(HttpHandler handler) throws IOException {
            var server = new HttpServer(this, handler);
            server.acceptor.start();
            server.watchdog.start();
            return server;
        }
    }
}
