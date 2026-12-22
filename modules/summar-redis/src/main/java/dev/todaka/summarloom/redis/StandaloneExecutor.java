package dev.todaka.summarloom.redis;

import dev.todaka.summarloom.core.ConnectionPool;
import dev.todaka.summarloom.core.Deadline;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

/** Runs commands on a single server. */
final class StandaloneExecutor implements CommandExecutor {

    /** Larger pipelines are sent in parts, so that the replies do not take too much memory in the server. */
    static final int MAX_PIPELINE = 1000;

    private final RedisProperties properties;
    private final RedisNode node;
    private final Nodes nodes;

    StandaloneExecutor(RedisProperties properties) {
        this.properties = properties;
        this.node = new RedisNode(properties.host(), properties.port());
        this.nodes = new Nodes(properties);
    }

    @Override
    public Object execute(Command command) {
        return execute(node, command);
    }

    @Override
    public Object execute(RedisNode node, Command command) {
        return nodes.exchange(node, List.of(command), properties.timeout().plus(command.blocking())).getFirst();
    }

    @Override
    public List<Object> pipeline(List<Command> commands) {
        var replies = new ArrayList<Object>(commands.size());
        for (int start = 0; start < commands.size(); start += MAX_PIPELINE) {
            var part = commands.subList(start, Math.min(commands.size(), start + MAX_PIPELINE));
            replies.addAll(nodes.exchange(node, part, properties.timeout().plus(blocking(part))));
        }
        return replies;
    }

    static Duration blocking(List<Command> commands) {
        return commands.stream().map(Command::blocking).reduce(Duration.ZERO, Duration::plus);
    }

    @Override
    @SuppressWarnings("unchecked") // EXEC returns a list
    public List<Object> transaction(List<Command> commands) {
        Object result = Transactions.result(nodes.exchange(node, Transactions.wrap(commands), properties.timeout()));
        if (result instanceof RedisError error) {
            throw new RedisCommandException(error);
        }
        return (List<Object>) result;
    }

    @Override
    public Watch watch(List<byte[]> keys) {
        var watch = new PinnedWatch(nodes.acquire(node), properties.timeout());
        if (watch.start(keys) instanceof RedisError error) {
            throw new RedisCommandException(error);
        }
        return watch;
    }

    /** Keeps the connection on which the server watches the keys. */
    static final class PinnedWatch implements Watch {
        private final ConnectionPool<RedisConnection>.Lease lease;
        private final Duration timeout;
        /** Whether the connection was given back, after which others may use it. */
        private boolean released;

        PinnedWatch(ConnectionPool<RedisConnection>.Lease lease, Duration timeout) {
            this.lease = lease;
            this.timeout = timeout;
        }

        private void release(boolean reusable) {
            released = true;
            lease.release(reusable);
        }

        /** Returns the reply, which can be an error. In this case, this object is closed. */
        Object start(List<byte[]> keys) {
            Object reply = null;
            boolean watching = false;
            try {
                reply = lease.connection().exchange(List.of(Command.of("WATCH").keys(keys)), true,
                        Deadline.after(timeout)).getFirst();
                watching = !(reply instanceof RedisError);
                return reply;
            } finally {
                if (!watching) {
                    release(false);
                }
            }
        }

        @Override
        public Object execute(Command command) {
            return lease.connection().exchange(List.of(command), false,
                    Deadline.after(timeout.plus(command.blocking()))).getFirst();
        }

        @Override
        public void add(List<byte[]> keys) {
            if (start(keys) instanceof RedisError error) {
                throw new RedisCommandException(error);
            }
        }

        @Override
        @SuppressWarnings("unchecked") // EXEC returns a list
        public List<Object> run(List<Command> commands) {
            try {
                var replies = lease.connection().exchange(Transactions.wrap(commands), false, Deadline.after(timeout));
                if (!(replies.getLast() instanceof RedisError error) || error.code().equals("EXECABORT")) {
                    lease.connection().unwatched();
                }
                Object result = Transactions.result(replies);
                if (result instanceof RedisError error) {
                    if (error.isRedirection()) {
                        // The keys are being moved to another node, which does not watch them
                        return null;
                    }
                    throw new RedisCommandException(error);
                }
                return (List<Object>) result;
            } finally {
                release(lease.connection().isReusable());
            }
        }

        @Override
        public void close() {
            if (released) {
                return;
            }
            boolean reusable = false;
            try {
                Object reply = lease.connection().exchange(List.of(Command.of("UNWATCH")), false, Deadline.after(timeout))
                        .getFirst();
                if (!(reply instanceof RedisError)) {
                    lease.connection().unwatched();
                }
                reusable = lease.connection().isReusable();
            } catch (RedisConnectionFailureException _) {
                // Closing the connection has the same effect
            } finally {
                release(reusable);
            }
        }
    }

    @Override
    public List<List<Integer>> group(List<byte[]> keys) {
        return List.of(IntStream.range(0, keys.size()).boxed().toList());
    }

    @Override
    public List<RedisNode> masters() {
        return List.of(node);
    }

    @Override
    public RedisConnection openSubscriber(Duration timeout) {
        return RedisConnection.open(node, properties, Deadline.after(timeout));
    }

    @Override
    public void close() {
        nodes.close();
    }
}
