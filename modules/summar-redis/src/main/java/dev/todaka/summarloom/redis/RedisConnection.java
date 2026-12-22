package dev.todaka.summarloom.redis;

import dev.todaka.summarloom.core.ClientTls;
import dev.todaka.summarloom.core.Deadline;
import dev.todaka.summarloom.core.SocketConnection;
import dev.todaka.summarloom.redis.RedisProperties.VerifyMode;
import dev.todaka.summarloom.redis.RespReader.MalformedReplyException;
import dev.todaka.summarloom.redis.RespReader.Push;
import dev.todaka.summarloom.redis.SessionState.Phase;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/** A connection to one server. Used by one thread at a time, except for sending in subscriptions. */
final class RedisConnection {

    private static final Duration WRITE_TIMEOUT = Duration.ofSeconds(30);

    private static final System.Logger LOG = System.getLogger(RedisConnection.class.getName());
    private static final AtomicBoolean WARNED = new AtomicBoolean();

    private final RedisNode node;
    private final SocketConnection socket;
    private final RespReader reader;
    private final SessionState state = new SessionState();
    private final ReentrantLock writeLock = new ReentrantLock();
    /** Whether the server has become a replica, so that another one must be found. */
    private boolean demoted;

    private RedisConnection(RedisNode node, SocketConnection socket) {
        this.node = node;
        this.socket = socket;
        this.reader = new RespReader(socket.reader());
    }

    /** @throws RedisConnectionFailureException if the server cannot be reached */
    static RedisConnection open(RedisNode node, RedisProperties properties, Deadline limit) {
        Duration timeout = limit.remaining().compareTo(properties.connectTimeout()) < 0
                ? limit.remaining() : properties.connectTimeout();
        Deadline deadline = Deadline.after(timeout);
        try {
            var connection = new RedisConnection(node,
                    SocketConnection.open(node.host(), node.port(), deadline, WRITE_TIMEOUT));
            try {
                connection.start(properties, deadline);
                return connection;
            } finally {
                if (connection.state.phase() != Phase.READY) {
                    connection.close();
                }
            }
        } catch (IOException e) {
            throw new RedisConnectionFailureException("Cannot connect to Redis at " + node + ": " + e, e);
        }
    }

    private void start(RedisProperties properties, Deadline deadline) throws IOException {
        socket.readBy(deadline);
        if (properties.ssl().enabled()) {
            startTls(properties.ssl(), deadline);
        } else if (properties.password() != null && !socket.socket().getInetAddress().isLoopbackAddress()
                && WARNED.compareAndSet(false, true)) {
            LOG.log(System.Logger.Level.WARNING, "The password for Redis is sent without encryption. "
                    + "Set summar.data.redis.ssl.enabled=true if the server supports it");
        }
        var hello = Command.of("HELLO", "3");
        if (properties.password() != null) {
            hello.arg("AUTH").arg(properties.username() == null ? "default" : properties.username())
                    .arg(properties.password());
        }
        if (properties.clientName() != null) {
            hello.arg("SETNAME").arg(properties.clientName());
        }
        call(hello);
        if (properties.database() != 0) {
            call(Command.of("SELECT").arg(properties.database()));
        }
        state.connected();
    }

    private void startTls(RedisProperties.Ssl ssl, Deadline deadline) throws IOException {
        var context = ssl.verifyMode() == VerifyMode.NONE ? ClientTls.trustingEveryone()
                : ClientTls.verifying(ssl.caCertificate() == null ? null
                        : new ClientTls.Trust(ssl.caCertificate(), "PEM", null));
        socket.startClientTls(context.getSocketFactory(), node.host(), ssl.verifyMode() == VerifyMode.FULL,
                deadline.remaining());
    }

    /** Runs a command while connecting. */
    private void call(Command command) throws IOException {
        write(List.of(command));
        if (reader.read() instanceof RedisError error) {
            if (error.code().equals("LOADING")) {
                // Like a server that has not been started yet
                throw new IOException(error.message());
            }
            throw new RedisCommandException(error);
        }
    }

    private void write(List<Command> commands) throws IOException {
        var out = new ByteArrayOutputStream();
        commands.forEach(command -> command.writeTo(out));
        writeLock.lock();
        try {
            socket.output().write(out.toByteArray());
        } finally {
            writeLock.unlock();
        }
    }

    /**
     * Sends the commands together and returns their replies, some of which can be errors.
     *
     * @param watch whether the commands start watching keys
     * @throws RedisConnectionFailureException if the connection is lost. The server may have run any
     *         of the commands
     */
    List<Object> exchange(List<Command> commands, boolean watch, Deadline deadline) {
        try {
            state.send(commands.size(), watch);
            socket.readBy(deadline);
            write(commands);
            var replies = new ArrayList<Object>(commands.size());
            while (state.pending() > 0) {
                Object reply = reader.read();
                if (reply instanceof Push) {
                    continue;
                }
                state.reply();
                demoted |= reply instanceof RedisError error && error.code().equals("READONLY");
                replies.add(reply);
            }
            return replies;
        } catch (SocketTimeoutException e) {
            close();
            throw new RedisCommandTimeoutException("Redis at " + node + " has not replied in time to "
                    + commands.getFirst() + ", but may have run it", e);
        } catch (IOException | IllegalStateException e) {
            close();
            throw new RedisConnectionFailureException("The connection to Redis at " + node + " was lost during "
                    + commands.getFirst() + ", which the server may have run: " + e.getMessage(), e);
        } catch (Throwable e) {
            close();
            throw e;
        }
    }

    /** The server has confirmed that it watches no keys anymore. */
    void unwatched() {
        state.unwatched();
    }

    boolean isReusable() {
        return state.isReusable() && !demoted;
    }

    boolean isValid(Duration timeout) {
        try {
            return !(exchange(List.of(Command.of("PING")), false, Deadline.after(timeout)).getFirst() instanceof RedisError);
        } catch (RedisException _) {
            return false;
        }
    }

    /** Sends a command that changes the subscriptions of this connection. Can be called by any thread. */
    void send(Command command) throws IOException {
        write(List.of(command));
    }

    /**
     * Returns the next message of the server, or null if there is none within the timeout.
     *
     * @throws IOException if the connection is lost
     */
    Push receive(Duration timeout) throws IOException {
        socket.readTimeout(timeout);
        try {
            socket.reader().awaitData();
        } catch (SocketTimeoutException _) {
            return null;
        }
        return switch (reader.read()) {
            case Push push -> push;
            case RedisError error -> throw new RedisCommandException(error);
            // The reply to PING
            case String reply -> new Push(List.of(reply));
            case null, default -> throw new MalformedReplyException("Unexpected reply");
        };
    }

    void close() {
        state.abort();
        socket.abort();
    }
}
