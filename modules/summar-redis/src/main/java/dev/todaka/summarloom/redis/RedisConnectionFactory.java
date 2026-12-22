package dev.todaka.summarloom.redis;

/**
 * Access to a single Redis server or a cluster, depending on the settings. Opens connections when
 * they are needed. Should be shared by the whole application.
 */
public final class RedisConnectionFactory implements AutoCloseable {

    private final CommandExecutor executor;

    public RedisConnectionFactory(RedisProperties properties) {
        this.executor = properties.cluster() == null ? new StandaloneExecutor(properties)
                : new ClusterExecutor(properties);
    }

    CommandExecutor executor() {
        return executor;
    }

    @Override
    public void close() {
        executor.close();
    }
}
