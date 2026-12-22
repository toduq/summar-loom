package dev.todaka.summarloom.core;

import dev.todaka.summarloom.core.PoolState.Claim;
import dev.todaka.summarloom.core.PoolState.Status;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A pool of connections of any kind. They are opened when they are needed for the first time. The
 * transitions follow specs/core/pool.qnt.
 */
public final class ConnectionPool<C> implements AutoCloseable {

    /** How to work with the connections. */
    public interface Connector<C> {

        /** Opens a connection by the deadline, or throws an exception, which the pool passes on. */
        C open(Deadline deadline);

        /** Asks the server whether the connection still works. */
        boolean isValid(C connection, Duration timeout);

        void close(C connection);
    }

    /**
     * The settings of a pool.
     *
     * @param maximumSize how many connections can be open at once
     * @param connectionTimeout how long to wait for a connection, including the time to open one
     * @param idleTimeout how long unused connections are kept
     * @param maxLifetime when to replace connections
     * @param validationTimeout how long the check whether a connection still works may take
     */
    public record Settings(int maximumSize, Duration connectionTimeout, Duration idleTimeout, Duration maxLifetime,
            Duration validationTimeout) {
        public Settings {
            if (maximumSize < 1) {
                throw new IllegalArgumentException("The maximum pool size must be at least 1");
            }
        }
    }

    /** Thrown if the pool cannot provide a connection for a reason other than a failure to open one. */
    public static final class UnavailableException extends RuntimeException {
        UnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** An open connection. Its fields change only while a claim holds it, or under the lock. */
    private static final class Entry<C> {
        final C connection;
        final Deadline retirement;
        long lastUsed = System.nanoTime();

        Entry(C connection, Duration maxLifetime) {
            this.connection = connection;
            // Spread out a little, so that connections opened together are not replaced together
            double factor = 1 - ThreadLocalRandom.current().nextDouble(0.025);
            this.retirement = Deadline.after(Duration.ofNanos((long) (maxLifetime.toNanos() * factor)));
        }

        Duration idleTime() {
            return Duration.ofNanos(System.nanoTime() - lastUsed);
        }
    }

    /** The right to use a connection until it is given back. */
    public final class Lease {
        private final Claim<Entry<C>> claim;
        private final C connection;
        private final AtomicBoolean returned = new AtomicBoolean();

        private Lease(Claim<Entry<C>> claim) {
            this.claim = claim;
            this.connection = claim.connection().connection;
        }

        public C connection() {
            return connection;
        }

        /**
         * Gives the connection back. Further calls have no effect.
         *
         * @param reusable whether others can use the connection. Otherwise, the pool closes it
         */
        public void release(boolean reusable) {
            if (returned.compareAndSet(false, true)) {
                if (!reusable) {
                    connector.close(connection);
                }
                giveBack(claim, reusable);
            }
        }
    }

    private static final System.Logger LOG = System.getLogger(ConnectionPool.class.getName());

    /** Connections used more recently are assumed to work, which saves a round trip. */
    private static final Duration VALIDATION_INTERVAL = Duration.ofMillis(500);
    private static final Duration MAINTENANCE_INTERVAL = Duration.ofSeconds(30);

    private final Connector<C> connector;
    private final Settings settings;
    private final ReentrantLock lock = new ReentrantLock();
    private final Map<Claim<Entry<C>>, Condition> waiting = new HashMap<>();
    private final PoolState<Entry<C>> state;
    private final Thread maintenance;

    public ConnectionPool(Connector<C> connector, Settings settings) {
        this.connector = connector;
        this.settings = settings;
        this.state = new PoolState<>(settings.maximumSize());
        this.maintenance = Thread.ofVirtual().name("connection-pool").start(this::maintain);
    }

    /**
     * Waits for a connection.
     *
     * @throws UnavailableException if none becomes available in time, or the pool is closed
     */
    public Lease acquire() {
        Deadline deadline = Deadline.after(settings.connectionTimeout());
        while (true) {
            Claim<Entry<C>> claim = claim(deadline);
            if (claim.status() == Status.CONNECTING) {
                open(claim, deadline);
            } else if (!isUsable(claim.connection())) {
                connector.close(claim.connection().connection);
                giveBack(claim, false);
                continue;
            }
            return new Lease(claim);
        }
    }

    /** Waits until the claim is granted. */
    private Claim<Entry<C>> claim(Deadline deadline) {
        lock.lock();
        try {
            if (state.isClosed()) {
                throw closed();
            }
            Claim<Entry<C>> claim = state.acquire();
            if (claim.status() != Status.WAITING) {
                return claim;
            }
            Condition condition = lock.newCondition();
            waiting.put(claim, condition);
            try {
                while (claim.status() == Status.WAITING) {
                    long nanos = deadline.remaining().toNanos();
                    if (nanos == 0) {
                        String message = "No connection became available within " + settings.connectionTimeout()
                                + " (open: " + state.size() + ", waiting: " + state.waitingCount() + ")";
                        state.giveUp(claim);
                        throw new UnavailableException(message, null);
                    }
                    condition.awaitNanos(nanos);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                if (claim.status() == Status.WAITING) {
                    state.giveUp(claim);
                    throw new UnavailableException("Interrupted while waiting for a connection", e);
                }
                // Granted at the same moment. The interruption takes effect at the next blocking operation
            } finally {
                waiting.remove(claim);
            }
            if (claim.status() == Status.FAILED) {
                throw closed();
            }
            return claim;
        } finally {
            lock.unlock();
        }
    }

    private static UnavailableException closed() {
        return new UnavailableException("The connection pool is closed", null);
    }

    private void open(Claim<Entry<C>> claim, Deadline deadline) {
        Entry<C> entry = null;
        try {
            entry = new Entry<>(connector.open(deadline), settings.maxLifetime());
        } finally {
            lock.lock();
            try {
                if (entry == null) {
                    wake(state.openFailed(claim));
                } else {
                    state.opened(claim, entry);
                }
            } finally {
                lock.unlock();
            }
        }
    }

    private boolean isUsable(Entry<C> entry) {
        return !entry.retirement.isExpired() && (entry.idleTime().compareTo(VALIDATION_INTERVAL) < 0
                || connector.isValid(entry.connection, settings.validationTimeout()));
    }

    /**
     * Returns a connection to the pool.
     *
     * @param reusable false if the caller has closed the connection
     */
    private void giveBack(Claim<Entry<C>> claim, boolean reusable) {
        Entry<C> entry = claim.connection();
        lock.lock();
        try {
            entry.lastUsed = System.nanoTime();
            if (!state.isClosed() || !reusable) {
                wake(reusable ? state.release(claim) : state.discard(claim));
                return;
            }
        } finally {
            lock.unlock();
        }
        // Closed before its slot is given up, so that there are never too many connections
        connector.close(entry.connection);
        giveBack(claim, false);
    }

    private void wake(Claim<Entry<C>> claim) {
        if (claim != null) {
            waiting.get(claim).signal();
        }
    }

    /** Closes connections that are no longer needed. */
    private void maintain() {
        try {
            while (true) {
                Thread.sleep(MAINTENANCE_INTERVAL);
                Claim<Entry<C>> claim;
                while ((claim = acquireOutdated()) != null) {
                    connector.close(claim.connection().connection);
                    giveBack(claim, false);
                }
            }
        } catch (InterruptedException _) {
            // Closed
        }
    }

    private Claim<Entry<C>> acquireOutdated() {
        lock.lock();
        try {
            return state.acquireIdle(entry -> entry.retirement.isExpired()
                    || entry.idleTime().compareTo(settings.idleTimeout()) > 0);
        } finally {
            lock.unlock();
        }
    }

    public boolean isClosed() {
        lock.lock();
        try {
            return state.isClosed();
        } finally {
            lock.unlock();
        }
    }

    /** Refuses new requests and closes the idle connections now, and the others when they are returned. */
    @Override
    public void close() {
        List<Entry<C>> idle;
        lock.lock();
        try {
            if (state.isClosed()) {
                return;
            }
            var refused = new ArrayList<Claim<Entry<C>>>();
            idle = state.close(refused);
            refused.forEach(this::wake);
            int used = state.size();
            if (used > 0) {
                LOG.log(System.Logger.Level.WARNING, "Closing the pool while " + used + " connections are in use");
            }
        } finally {
            lock.unlock();
        }
        maintenance.interrupt();
        idle.forEach(entry -> connector.close(entry.connection));
    }
}
