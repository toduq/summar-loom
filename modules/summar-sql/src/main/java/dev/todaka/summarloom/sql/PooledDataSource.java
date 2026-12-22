package dev.todaka.summarloom.sql;

import dev.todaka.summarloom.context.DefaultValue;
import dev.todaka.summarloom.core.ConnectionPool;
import dev.todaka.summarloom.core.Deadline;
import java.time.Duration;
import java.util.List;
import java.util.ServiceLoader;
import java.util.concurrent.atomic.AtomicReference;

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

    private final ConnectionFactory factory;
    private final ConnectionPool<Connection> pool;

    public PooledDataSource(ConnectionFactory factory, Settings settings) {
        this.factory = factory;
        this.pool = new ConnectionPool<>(new ConnectionPool.Connector<>() {
            @Override
            public Connection open(Deadline deadline) {
                return factory.connect(deadline);
            }

            @Override
            public boolean isValid(Connection connection, Duration timeout) {
                return connection.isValid(timeout);
            }

            @Override
            public void close(Connection connection) {
                connection.close();
            }
        }, new ConnectionPool.Settings(settings.maximumPoolSize(), settings.connectionTimeout(),
                settings.idleTimeout(), settings.maxLifetime(), settings.validationTimeout()));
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
    public SqlSyntax syntax() {
        return factory.syntax();
    }

    @Override
    public Connection getConnection() {
        try {
            return new PooledConnection(pool.acquire());
        } catch (ConnectionPool.UnavailableException e) {
            throw new CannotGetConnectionException(e.getMessage(), e);
        }
    }

    /** Refuses new requests and closes the idle connections now, and the others when they are returned. */
    @Override
    public void close() {
        pool.close();
    }

    /** What callers get. After closing, it no longer reaches the connection, which others may use. */
    private static final class PooledConnection implements Connection {

        private final ConnectionPool<Connection>.Lease lease;
        private final AtomicReference<Connection> target;

        PooledConnection(ConnectionPool<Connection>.Lease lease) {
            this.lease = lease;
            this.target = new AtomicReference<>(lease.connection());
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
        public UpdateResult updateReturningKeys(String sql, List<?> parameters, List<String> keyColumns,
                Duration timeout) {
            return target().updateReturningKeys(sql, parameters, keyColumns, timeout);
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
                lease.release(connection.isReusable());
            }
        }
    }
}
