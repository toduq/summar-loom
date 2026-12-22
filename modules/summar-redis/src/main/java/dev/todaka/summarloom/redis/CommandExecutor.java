package dev.todaka.summarloom.redis;

import java.time.Duration;
import java.util.List;

/** Runs commands on a single server or a cluster. */
interface CommandExecutor extends AutoCloseable {

    /** A connection on which the server watches keys. */
    interface Watch extends AutoCloseable {

        /**
         * Runs a command on the connection that watches. Taking another one from the pool could make all
         * threads wait for each other.
         */
        Object execute(Command command);

        /** Watches further keys. */
        void add(List<byte[]> keys);

        /** Runs a transaction, after which nothing is watched. Returns null if a watched key has changed. */
        List<Object> run(List<Command> commands);

        /** Stops watching. */
        @Override
        void close();
    }

    /** Returns the reply, which can be an error. */
    Object execute(Command command);

    /** Runs independent commands with as few round trips as possible. Returns their replies in the same order. */
    List<Object> pipeline(List<Command> commands);

    /** Runs all commands as one transaction, or none. */
    List<Object> transaction(List<Command> commands);

    Watch watch(List<byte[]> keys);

    /** Splits the indexes of the keys into groups, each of which can be used in one command. */
    List<List<Integer>> group(List<byte[]> keys);

    /** Returns the servers that together have all keys. */
    List<RedisNode> masters();

    /** Runs a command on a certain server. */
    Object execute(RedisNode node, Command command);

    /** Opens a connection for subscriptions, which the caller must close. */
    RedisConnection openSubscriber(Duration timeout);

    @Override
    void close();
}
