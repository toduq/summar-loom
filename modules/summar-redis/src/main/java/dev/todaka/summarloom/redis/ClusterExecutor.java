package dev.todaka.summarloom.redis;

import dev.todaka.summarloom.core.Deadline;
import dev.todaka.summarloom.redis.Nodes.UnreachableException;
import dev.todaka.summarloom.redis.StandaloneExecutor.PinnedWatch;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

/** Runs commands on the nodes of a cluster that own the keys. Never uses replicas. */
final class ClusterExecutor implements CommandExecutor {

    private static final Duration FIRST_DELAY = Duration.ofMillis(100);
    private static final Duration MAX_DELAY = Duration.ofSeconds(2);
    private static final Duration DISCOVERY_TIMEOUT = Duration.ofSeconds(5);

    private static final System.Logger LOG = System.getLogger(ClusterExecutor.class.getName());

    private final RedisProperties properties;
    private final List<RedisNode> seeds;
    private final Nodes nodes;
    private final ReentrantLock refreshLock = new ReentrantLock();
    private final AtomicBoolean refreshing = new AtomicBoolean();
    /** Replaced as a whole when the client asks the cluster; null before that. */
    private volatile Slots slots;

    ClusterExecutor(RedisProperties properties) {
        this.properties = properties;
        this.seeds = properties.cluster().nodes().stream().map(RedisNode::parse).toList();
        this.nodes = new Nodes(properties);
    }

    private Slots slots() {
        Slots current = slots;
        return current != null ? current : refresh(null);
    }

    /**
     * Asks the cluster which node owns which slot, unless another thread has replaced the outdated
     * answer in the meantime.
     */
    private Slots refresh(Slots outdated) {
        refreshLock.lock();
        try {
            if (slots != outdated) {
                return slots;
            }
            var candidates = new ArrayList<RedisNode>();
            if (slots != null) {
                candidates.addAll(slots.masters());
                Collections.shuffle(candidates);
            }
            candidates.addAll(seeds);
            RedisException failure = null;
            for (RedisNode node : new LinkedHashSet<>(candidates)) {
                try {
                    Object reply = nodes.exchange(node, List.of(Command.of("CLUSTER", "SLOTS")), DISCOVERY_TIMEOUT).getFirst();
                    if (reply instanceof RedisError error) {
                        throw new RedisCommandException(error);
                    }
                    Slots found = parse(reply, node);
                    slots = found;
                    nodes.retain(found.masters());
                    return found;
                } catch (RedisException e) {
                    failure = e;
                }
            }
            if (failure instanceof RedisCommandException) {
                // For example, a wrong password, or a server that is not part of a cluster
                throw failure;
            }
            throw new RedisConnectionFailureException("No node of the Redis cluster can be reached. "
                    + failure.getMessage(), failure);
        } finally {
            refreshLock.unlock();
        }
    }

    /** Each range consists of the first and last slot, the master, and its replicas. */
    private static Slots parse(Object reply, RedisNode sender) {
        try {
            record Range(int first, int last, RedisNode master) {}
            var ranges = new ArrayList<Range>();
            if (!(reply instanceof List<?> elements)) {
                throw new IllegalArgumentException("Not a list");
            }
            for (Object element : elements) {
                var range = (List<?>) element;
                if (!(range.get(2) instanceof List<?> master)) {
                    throw new IllegalArgumentException("No master");
                }
                String host = master.get(0) == null ? "" : new String((byte[]) master.get(0), StandardCharsets.UTF_8);
                int first = Math.toIntExact((Long) range.get(0));
                int last = Math.toIntExact((Long) range.get(1));
                if (first < 0 || last < first || last >= Slots.COUNT) {
                    throw new IllegalArgumentException("Invalid slots");
                }
                ranges.add(new Range(first, last, RedisNode.parse(host + ":" + master.get(1), sender.host())));
            }
            if (ranges.isEmpty()) {
                throw new RedisConnectionFailureException("Redis at " + sender + " knows no node with slots", null);
            }
            var slots = new Slots(ranges.stream().map(Range::master).toList());
            for (Range range : ranges) {
                for (int slot = range.first; slot <= range.last; slot++) {
                    slots.set(slot, range.master);
                }
            }
            return slots;
        } catch (ClassCastException | NullPointerException | IndexOutOfBoundsException | IllegalArgumentException
                | ArithmeticException e) {
            throw new RedisConnectionFailureException("Redis at " + sender + " has described the cluster incorrectly", e);
        }
    }

    /** Several slots often move together, so the client asks for all of them after the first one. */
    private void refreshLater(Slots outdated) {
        if (refreshing.compareAndSet(false, true)) {
            Thread.ofVirtual().name("redis-cluster-refresh").start(() -> {
                try {
                    refresh(outdated);
                } catch (RedisException e) {
                    LOG.log(System.Logger.Level.DEBUG, "Cannot update the state of the cluster", e);
                } finally {
                    refreshing.set(false);
                }
            });
        }
    }

    /** Returns the slot that all keys have in common, or -1 without keys. */
    private static int slot(List<byte[]> keys) {
        int slot = -1;
        for (byte[] key : keys) {
            int next = Slots.of(key);
            if (slot >= 0 && next != slot) {
                throw new IllegalArgumentException("The keys belong to different slots of the cluster, but must be used "
                        + "together. Give them a common part in braces, such as {user:1}:name and {user:1}:email");
            }
            slot = next;
        }
        return slot;
    }

    /** Returns the slot whose owner gets the command, or -1 for any node. */
    private static int routingSlot(Command command) {
        return command.keys().isEmpty() && command.route() != null ? Slots.of(command.route()) : slot(command.keys());
    }

    private static int slotOf(List<Command> commands) {
        return slot(commands.stream().flatMap(command -> command.keys().stream()).toList());
    }

    @FunctionalInterface
    private interface Attempt {
        /** Returns the reply. A redirection means that the node has run nothing. */
        Object run(RedisNode node, boolean asking);
    }

    /** Finds the right node, trying again as long as nothing was run. */
    private Object route(int slot, Duration timeout, Attempt attempt) {
        Deadline deadline = Deadline.after(timeout);
        Slots used = slots();
        var redirects = new Redirects(used.owner(slot), properties.cluster().maxRedirects());
        int failures = 0;
        while (true) {
            RedisException failure;
            boolean again;
            try {
                Object reply = attempt.run(redirects.target(), redirects.isAsking());
                if (!(reply instanceof RedisError error)) {
                    redirects.ok();
                    return reply;
                } else if (!error.isRedirection()) {
                    redirects.refused();
                    return reply;
                }
                failure = new RedisCommandException(error);
                switch (error.code()) {
                    case "MOVED" -> {
                        RedisNode owner = error.node(redirects.target());
                        if (slot >= 0) {
                            used.set(slot, owner);
                        }
                        refreshLater(used);
                        again = redirects.moved(owner);
                    }
                    case "ASK" -> again = redirects.ask(error.node(redirects.target()));
                    case "TRYAGAIN" -> {
                        pause(failures++, deadline);
                        again = redirects.tryAgain();
                    }
                    default -> {
                        pause(failures++, deadline);
                        used = refreshed(used);
                        again = redirects.restart(used.owner(slot));
                    }
                }
            } catch (UnreachableException e) {
                failure = e;
                pause(failures++, deadline);
                used = refreshed(used);
                again = redirects.restart(used.owner(slot));
            } catch (RedisConnectionFailureException e) {
                redirects.lost();
                throw e;
            }
            if (!again || deadline.isExpired()) {
                throw failure;
            }
        }
    }

    private Slots refreshed(Slots outdated) {
        try {
            return refresh(outdated);
        } catch (RedisConnectionFailureException _) {
            // The next attempt will tell whether the cluster is still unreachable
            return outdated;
        }
    }

    /** Waits longer after every failure, and never past the deadline. */
    private static void pause(int failures, Deadline deadline) {
        long delay = Math.min(MAX_DELAY.toMillis(), FIRST_DELAY.toMillis() << Math.min(failures, 10));
        delay = ThreadLocalRandom.current().nextLong(delay / 2, delay + 1);
        try {
            Thread.sleep(Math.min(delay, deadline.remaining().toMillis()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RedisConnectionFailureException("Interrupted while waiting for the Redis cluster", e);
        }
    }

    @Override
    public Object execute(Command command) {
        Duration timeout = properties.timeout().plus(command.blocking());
        return route(routingSlot(command), timeout, (node, asking) -> nodes.exchange(node,
                asking ? List.of(Command.of("ASKING"), command) : List.of(command), timeout).getLast());
    }

    @Override
    public Object execute(RedisNode node, Command command) {
        return nodes.exchange(node, List.of(command), properties.timeout()).getFirst();
    }

    @Override
    public List<Object> pipeline(List<Command> commands) {
        Slots current = slots();
        // Checked first, so that nothing is run if a command is wrong
        var indexes = new LinkedHashMap<RedisNode, List<Integer>>();
        for (int i = 0; i < commands.size(); i++) {
            indexes.computeIfAbsent(current.owner(routingSlot(commands.get(i))), _ -> new ArrayList<>()).add(i);
        }
        var replies = new Object[commands.size()];
        var remaining = new ArrayList<Integer>();
        // One node after another, because holding several connections could cause a deadlock
        for (Map.Entry<RedisNode, List<Integer>> entry : indexes.entrySet()) {
            for (int start = 0; start < entry.getValue().size(); start += StandaloneExecutor.MAX_PIPELINE) {
                var part = entry.getValue().subList(start,
                        Math.min(entry.getValue().size(), start + StandaloneExecutor.MAX_PIPELINE));
                var batch = part.stream().map(commands::get).toList();
                List<Object> results;
                try {
                    results = nodes.exchange(entry.getKey(), batch,
                            properties.timeout().plus(StandaloneExecutor.blocking(batch)));
                } catch (UnreachableException _) {
                    remaining.addAll(part);
                    continue;
                }
                for (int i = 0; i < part.size(); i++) {
                    if (results.get(i) instanceof RedisError error && error.isRedirection()) {
                        remaining.add(part.get(i));
                    } else {
                        replies[part.get(i)] = results.get(i);
                    }
                }
            }
        }
        for (int index : remaining) {
            replies[index] = execute(commands.get(index));
        }
        return Collections.unmodifiableList(Arrays.asList(replies));
    }

    @Override
    @SuppressWarnings("unchecked") // EXEC returns a list
    public List<Object> transaction(List<Command> commands) {
        Object result = route(slotOf(commands), properties.timeout(), (node, _) ->
                withoutAsk(Transactions.result(nodes.exchange(node, Transactions.wrap(commands), properties.timeout()))));
        if (result instanceof RedisError error) {
            throw new RedisCommandException(error);
        }
        return (List<Object>) result;
    }

    /** ASKING applies to one command and not to a transaction, which therefore waits until the slot has moved. */
    private static Object withoutAsk(Object reply) {
        return reply instanceof RedisError error && error.code().equals("ASK")
                ? new RedisError("TRYAGAIN The slot of the transaction is being moved") : reply;
    }

    @Override
    public Watch watch(List<byte[]> keys) {
        int slot = slot(keys);
        var pinned = new PinnedWatch[1];
        Object reply = route(slot, properties.timeout(), (node, _) -> {
            pinned[0] = new PinnedWatch(nodes.acquire(node), properties.timeout());
            return withoutAsk(pinned[0].start(keys));
        });
        if (reply instanceof RedisError error) {
            throw new RedisCommandException(error);
        }
        return new Watch() {
            @Override
            public Object execute(Command command) {
                if (!command.keys().isEmpty()) {
                    check(slot(command.keys()));
                }
                Object result = pinned[0].execute(command);
                // If the slot is being moved, another node must run the command, and the transaction will fail
                return result instanceof RedisError error && error.isRedirection()
                        ? ClusterExecutor.this.execute(command) : result;
            }

            @Override
            public void add(List<byte[]> more) {
                check(slot(more));
                pinned[0].add(more);
            }

            @Override
            public List<Object> run(List<Command> commands) {
                int used = slotOf(commands);
                if (used >= 0) {
                    check(used);
                }
                return pinned[0].run(commands);
            }

            private void check(int other) {
                if (other != slot) {
                    throw new IllegalArgumentException("The keys belong to a different slot of the cluster than the "
                            + "watched ones. Give them a common part in braces, such as {user:1}:name");
                }
            }

            @Override
            public void close() {
                pinned[0].close();
            }
        };
    }

    @Override
    public List<List<Integer>> group(List<byte[]> keys) {
        var groups = new LinkedHashMap<Integer, List<Integer>>();
        for (int i = 0; i < keys.size(); i++) {
            groups.computeIfAbsent(Slots.of(keys.get(i)), _ -> new ArrayList<>()).add(i);
        }
        return List.copyOf(groups.values());
    }

    @Override
    public List<RedisNode> masters() {
        // The current state, because a missing node would mean missing keys
        return refresh(slots).masters();
    }

    @Override
    public RedisConnection openSubscriber(Duration timeout) {
        Slots current = slots();
        try {
            // The nodes forward messages to each other, so it does not matter which one is used
            return RedisConnection.open(current.owner(-1), properties, Deadline.after(timeout));
        } catch (RedisConnectionFailureException e) {
            refreshed(current);
            throw e;
        }
    }

    @Override
    public void close() {
        nodes.close();
    }
}
