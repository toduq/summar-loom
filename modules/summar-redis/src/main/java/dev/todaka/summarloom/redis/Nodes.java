package dev.todaka.summarloom.redis;

import dev.todaka.summarloom.core.ConnectionPool;
import dev.todaka.summarloom.core.Deadline;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/** The connections to all servers, with a pool for each. */
final class Nodes implements AutoCloseable {

    /** Nothing was sent, because there was no connection. */
    static final class UnreachableException extends RedisConnectionFailureException {
        UnreachableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private static final Duration IDLE_TIMEOUT = Duration.ofMinutes(10);
    private static final Duration MAX_LIFETIME = Duration.ofMinutes(30);
    private static final Duration VALIDATION_TIMEOUT = Duration.ofSeconds(5);

    private final RedisProperties properties;
    private final ConcurrentHashMap<RedisNode, ConnectionPool<RedisConnection>> pools = new ConcurrentHashMap<>();
    private volatile boolean closed;

    Nodes(RedisProperties properties) {
        this.properties = properties;
    }

    private ConnectionPool<RedisConnection> createPool(RedisNode node) {
        return new ConnectionPool<>(new ConnectionPool.Connector<>() {
            @Override
            public RedisConnection open(Deadline deadline) {
                return RedisConnection.open(node, properties, deadline);
            }

            @Override
            public boolean isValid(RedisConnection connection, Duration timeout) {
                return connection.isValid(timeout);
            }

            @Override
            public void close(RedisConnection connection) {
                connection.close();
            }
        }, new ConnectionPool.Settings(properties.pool().maxActive(), properties.pool().maxWait(), IDLE_TIMEOUT,
                MAX_LIFETIME, VALIDATION_TIMEOUT));
    }

    /**
     * Returns a connection, which the caller must release.
     *
     * @throws UnreachableException if the server cannot be reached
     */
    ConnectionPool<RedisConnection>.Lease acquire(RedisNode node) {
        var pool = pools.computeIfAbsent(node, this::createPool);
        if (closed) {
            retain(List.of());
            throw new RedisConnectionFailureException("The Redis client is closed", null);
        }
        try {
            return pool.acquire();
        } catch (ConnectionPool.UnavailableException e) {
            if (pool.isClosed() && !closed) {
                // The node has just left the cluster
                throw new UnreachableException("Redis at " + node + " is no longer used", e);
            }
            throw new RedisConnectionFailureException(e.getMessage(), e);
        } catch (RedisConnectionFailureException e) {
            throw new UnreachableException(e.getMessage(), e.getCause());
        }
    }

    /** Sends the commands together to the node and returns their replies. */
    List<Object> exchange(RedisNode node, List<Command> commands, Duration timeout) {
        var lease = acquire(node);
        try {
            return lease.connection().exchange(commands, false, Deadline.after(timeout));
        } finally {
            lease.release(lease.connection().isReusable());
        }
    }

    /** Closes the connections to all other nodes. */
    void retain(Collection<RedisNode> nodes) {
        for (RedisNode node : List.copyOf(pools.keySet())) {
            if (!nodes.contains(node)) {
                var pool = pools.remove(node);
                if (pool != null) {
                    pool.close();
                }
            }
        }
    }

    @Override
    public void close() {
        closed = true;
        retain(List.of());
    }
}
