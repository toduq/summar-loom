package dev.todaka.summarloom.sql;

import dev.todaka.summarloom.context.DefaultValue;
import dev.todaka.summarloom.core.Deadline;
import dev.todaka.summarloom.sql.PoolState.Claim;
import dev.todaka.summarloom.sql.PoolState.Status;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/** A connection pool. Connections are opened when they are needed for the first time. */
public final class PooledDataSource implements DataSource, AutoCloseable {

    /**
     * The settings of a pool, named as in HikariCP.
     *
     * @param maximumPoolSize how many connections can be open at once
     * @param connectionTimeout how long to wait for a connection, including the time to open one
     * @param idleTimeout how long unused connections are kept
     * @param maxLifetime when to replace connections; should be shorter than any limit of the server
     * @param validationTimeout how long the check whether a connection still works may take
     */
    public record Settings(
            @DefaultValue("10") int maximumPoolSize,
            @DefaultValue("30s") Duration connectionTimeout,
            @DefaultValue("10m") Duration idleTimeout,
            @DefaultValue("30m") Duration maxLifetime,
            @DefaultValue("5s") Duration validationTimeout) {

        public static final Settings DEFAULT = new Settings(10, Duration.ofSeconds(30), Duration.ofMinutes(10),
                Duration.ofMinutes(30), Duration.ofSeconds(5));

        public Settings {
            if (maximumPoolSize < 1) {
                throw new IllegalArgumentException("The maximum pool size must be at least 1");
            }
        }
    }

    /** An open connection. Its fields change only while a claim holds it, or under the lock. */
    private static final class Entry {
        final Connection connection;
        final Deadline retirement;
        long lastUsed = System.nanoTime();

        Entry(Connection connection, Duration maxLifetime) {
            this.connection = connection;
            // Spread out a little, so that connections opened together are not replaced together
            double factor = 1 - ThreadLocalRandom.current().nextDouble(0.025);
            this.retirement = Deadline.after(Duration.ofNanos((long) (maxLifetime.toNanos() * factor)));
        }

        Duration idleTime() {
            return Duration.ofNanos(System.nanoTime() - lastUsed);
        }
    }

    private static final System.Logger LOG = System.getLogger(PooledDataSource.class.getName());

    /** Connections used more recently are assumed to work, which saves a round trip. */
    private static final Duration VALIDATION_INTERVAL = Duration.ofMillis(500);
    private static final Duration MAINTENANCE_INTERVAL = Duration.ofSeconds(30);

    private final ConnectionFactory factory;
    private final Settings settings;
    private final ReentrantLock lock = new ReentrantLock();
    private final Map<Claim<Entry>, Condition> waiting = new HashMap<>();
    private final PoolState<Entry> state;
    private final Thread maintenance;

    public PooledDataSource(ConnectionFactory factory, Settings settings) {
        this.factory = factory;
        this.settings = settings;
        this.state = new PoolState<>(settings.maximumPoolSize());
        this.maintenance = Thread.ofVirtual().name("connection-pool").start(this::maintain);
    }

    /** Finds the driver for the URL and creates a pool with the default settings. */
    public static PooledDataSource create(String url, String username, String password) {
        return create(url, username, password, Settings.DEFAULT);
    }

    public static PooledDataSource create(String url, String username, String password, Settings settings) {
        for (Driver driver : ServiceLoader.load(Driver.class)) {
            if (driver.acceptsUrl(url)) {
                return new PooledDataSource(driver.configure(url, username, password), settings);
            }
        }
        // Without the URL, which could contain a password
        throw new IllegalArgumentException("No driver found for the database URL. Is the module of the driver missing?");
    }

    @Override
    public boolean hasBackslashEscapes() {
        return factory.hasBackslashEscapes();
    }

    @Override
    public Connection getConnection() {
        Deadline deadline = Deadline.after(settings.connectionTimeout());
        while (true) {
            Claim<Entry> claim = claim(deadline);
            if (claim.status() == Status.CONNECTING) {
                open(claim, deadline);
            } else if (!isUsable(claim.connection())) {
                claim.connection().connection.close();
                giveBack(claim, false);
                continue;
            }
            return new PooledConnection(claim);
        }
    }

    /** Waits until the claim is granted. */
    private Claim<Entry> claim(Deadline deadline) {
        lock.lock();
        try {
            if (state.isClosed()) {
                throw closed();
            }
            Claim<Entry> claim = state.acquire();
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
                        throw new CannotGetConnectionException(message, null);
                    }
                    condition.awaitNanos(nanos);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                if (claim.status() == Status.WAITING) {
                    state.giveUp(claim);
                    throw new CannotGetConnectionException("Interrupted while waiting for a connection", e);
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

    private static CannotGetConnectionException closed() {
        return new CannotGetConnectionException("The connection pool is closed", null);
    }

    private void open(Claim<Entry> claim, Deadline deadline) {
        Entry entry = null;
        try {
            entry = new Entry(factory.connect(deadline), settings.maxLifetime());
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

    private boolean isUsable(Entry entry) {
        return !entry.retirement.isExpired() && (entry.idleTime().compareTo(VALIDATION_INTERVAL) < 0
                || entry.connection.isValid(settings.validationTimeout()));
    }

    /**
     * Returns a connection to the pool.
     *
     * @param reusable false if the caller has closed the connection
     */
    private void giveBack(Claim<Entry> claim, boolean reusable) {
        Entry entry = claim.connection();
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
        entry.connection.close();
        giveBack(claim, false);
    }

    private void wake(Claim<Entry> claim) {
        if (claim != null) {
            waiting.get(claim).signal();
        }
    }

    /** Closes connections that are no longer needed. */
    private void maintain() {
        try {
            while (true) {
                Thread.sleep(MAINTENANCE_INTERVAL);
                Claim<Entry> claim;
                while ((claim = acquireOutdated()) != null) {
                    claim.connection().connection.close();
                    giveBack(claim, false);
                }
            }
        } catch (InterruptedException _) {
            // Closed
        }
    }

    private Claim<Entry> acquireOutdated() {
        lock.lock();
        try {
            return state.acquireIdle(entry -> entry.retirement.isExpired()
                    || entry.idleTime().compareTo(settings.idleTimeout()) > 0);
        } finally {
            lock.unlock();
        }
    }

    /** Refuses new requests and closes the idle connections now, and the others when they are returned. */
    @Override
    public void close() {
        List<Entry> idle;
        lock.lock();
        try {
            if (state.isClosed()) {
                return;
            }
            var refused = new ArrayList<Claim<Entry>>();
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
        idle.forEach(entry -> entry.connection.close());
    }

    /** What callers get. After closing, it no longer reaches the connection, which others may use. */
    private final class PooledConnection implements Connection {

        private final Claim<Entry> claim;
        private final AtomicReference<Connection> target;

        PooledConnection(Claim<Entry> claim) {
            this.claim = claim;
            this.target = new AtomicReference<>(claim.connection().connection);
        }

        private Connection target() {
            Connection connection = target.get();
            if (connection == null) {
                throw new InvalidDataAccessApiUsageException("The connection is closed", null);
            }
            return connection;
        }

        @Override
        public ResultSet query(String sql, List<?> parameters, Duration timeout) {
            return target().query(sql, parameters, timeout);
        }

        @Override
        public UpdateResult update(String sql, List<?> parameters, Duration timeout) {
            return target().update(sql, parameters, timeout);
        }

        @Override
        public void begin(Isolation isolation, boolean readOnly) {
            target().begin(isolation, readOnly);
        }

        @Override
        public void commit() {
            target().commit();
        }

        @Override
        public void rollback() {
            target().rollback();
        }

        @Override
        public boolean isReusable() {
            return target().isReusable();
        }

        @Override
        public boolean isValid(Duration timeout) {
            return target().isValid(timeout);
        }

        @Override
        public void abort() {
            target().abort();
        }

        @Override
        public void close() {
            Connection connection = target.getAndSet(null);
            if (connection != null) {
                boolean reusable = connection.isReusable();
                if (!reusable) {
                    connection.close();
                }
                giveBack(claim, reusable);
            }
        }
    }
}
