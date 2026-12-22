package dev.todaka.summarloom.redis;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.IntStream;

/**
 * Runs Redis commands, with methods named as in Spring Data Redis. Thread-safe.
 *
 * <p>In a pipeline or transaction, all methods return null, and the results are returned at the end.
 * In a cluster, the keys of one command must belong to the same slot, except where noted.
 */
public class RedisTemplate<K, V> {

    private final CommandExecutor executor;
    private final CommandRunner runner;
    private final RedisSerializer<K> keySerializer;
    private final RedisSerializer<V> valueSerializer;
    private final RedisSerializer<?> hashKeySerializer;
    private final RedisSerializer<?> hashValueSerializer;

    /** Creates a template whose hashes have strings as keys, and values like all others. */
    public RedisTemplate(RedisConnectionFactory factory, RedisSerializer<K> keySerializer,
            RedisSerializer<V> valueSerializer) {
        this(factory, keySerializer, valueSerializer, RedisSerializer.string(), valueSerializer);
    }

    public RedisTemplate(RedisConnectionFactory factory, RedisSerializer<K> keySerializer,
            RedisSerializer<V> valueSerializer, RedisSerializer<?> hashKeySerializer,
            RedisSerializer<?> hashValueSerializer) {
        this(factory.executor(), new CommandRunner.Immediate(factory.executor()), keySerializer, valueSerializer,
                hashKeySerializer, hashValueSerializer);
    }

    private RedisTemplate(CommandExecutor executor, CommandRunner runner, RedisSerializer<K> keySerializer,
            RedisSerializer<V> valueSerializer, RedisSerializer<?> hashKeySerializer,
            RedisSerializer<?> hashValueSerializer) {
        this.executor = executor;
        this.runner = runner;
        this.keySerializer = keySerializer;
        this.valueSerializer = valueSerializer;
        this.hashKeySerializer = hashKeySerializer;
        this.hashValueSerializer = hashValueSerializer;
    }

    private RedisTemplate<K, V> with(CommandRunner other) {
        return new RedisTemplate<>(executor, other, keySerializer, valueSerializer, hashKeySerializer,
                hashValueSerializer);
    }

    // For the classes with the operations

    <T> T run(Command command, Function<Object, T> converter) {
        return runner.run(command, converter);
    }

    byte[] key(K key) {
        return keySerializer.serialize(notNull(key, "key"));
    }

    List<byte[]> keys(Collection<K> keys) {
        if (keys.isEmpty()) {
            throw new IllegalArgumentException("At least one key is required");
        }
        return keys.stream().map(this::key).toList();
    }

    byte[] value(V value) {
        return valueSerializer.serialize(notNull(value, "value"));
    }

    List<byte[]> values(Collection<? extends V> values) {
        if (values.isEmpty()) {
            throw new IllegalArgumentException("At least one value is required");
        }
        return values.stream().map(this::value).toList();
    }

    static <T> T notNull(T object, String name) {
        if (object == null) {
            throw new IllegalArgumentException("The " + name + " must not be null");
        }
        return object;
    }

    static long millis(Duration duration) {
        long millis = duration.toMillis();
        if (millis < 1) {
            throw new IllegalArgumentException("The duration must be at least one millisecond");
        }
        return millis;
    }

    V toValue(Object reply) {
        return Replies.toValue(reply, valueSerializer);
    }

    List<V> toList(Object reply) {
        return Replies.toList(reply, valueSerializer);
    }

    Set<V> toSet(Object reply) {
        return Replies.toSet(reply, valueSerializer);
    }

    Set<TypedTuple<V>> toTuples(Object reply) {
        return Replies.toTuples(reply, valueSerializer);
    }

    private K toKey(Object reply) {
        return Replies.toValue(reply, keySerializer);
    }

    /**
     * Runs a command for keys in different slots of a cluster, once for each slot. This is not atomic.
     *
     * @param command creates the command for the indexes of some of the keys
     * @return the replies together with the indexes, or null in a pipeline or transaction
     */
    <T> List<Part<T>> runForGroups(List<byte[]> keys, Function<List<Integer>, Command> command,
            Function<Object, T> converter, Function<Object, ?> queuedConverter) {
        if (!runner.isImmediate()) {
            // There is one result for each call, so the command cannot be split
            runner.run(command.apply(IntStream.range(0, keys.size()).boxed().toList()), queuedConverter);
            return null;
        }
        var groups = executor.group(keys);
        var parts = new ArrayList<Part<T>>();
        if (groups.size() == 1) {
            parts.add(new Part<>(groups.getFirst(), runner.run(command.apply(groups.getFirst()), converter)));
        } else {
            List<Object> replies = executor.pipeline(groups.stream().map(command).toList());
            for (int i = 0; i < groups.size(); i++) {
                parts.add(new Part<>(groups.get(i), Replies.convert(replies.get(i), converter)));
            }
        }
        return parts;
    }

    record Part<T>(List<Integer> indexes, T reply) {}

    private Long countForGroups(String name, Collection<K> keys) {
        List<byte[]> serialized = keys(keys);
        var parts = runForGroups(serialized, indexes -> Command.of(name).keys(indexes.stream().map(serialized::get).toList()),
                Replies::toLong, Replies::toLong);
        return parts == null ? null : parts.stream().mapToLong(Part::reply).sum();
    }

    // Keys

    /** Returns whether the key existed. */
    public Boolean delete(K key) {
        return run(Command.of("DEL").key(key(key)), Replies::toBoolean);
    }

    /** Returns how many keys existed. In a cluster, the keys can belong to different slots. */
    public Long delete(Collection<K> keys) {
        return countForGroups("DEL", keys);
    }

    /** Like {@link #delete(Object)}, but the server frees the memory later. */
    public Boolean unlink(K key) {
        return run(Command.of("UNLINK").key(key(key)), Replies::toBoolean);
    }

    public Long unlink(Collection<K> keys) {
        return countForGroups("UNLINK", keys);
    }

    public Boolean hasKey(K key) {
        return run(Command.of("EXISTS").key(key(key)), Replies::toBoolean);
    }

    public Long countExistingKeys(Collection<K> keys) {
        return countForGroups("EXISTS", keys);
    }

    /** Returns false if the key does not exist. */
    public Boolean expire(K key, Duration timeout) {
        return run(Command.of("PEXPIRE").key(key(key)).arg(millis(timeout)), Replies::toBoolean);
    }

    public Boolean expire(K key, long timeout, TimeUnit unit) {
        return expire(key, Duration.of(timeout, unit.toChronoUnit()));
    }

    public Boolean expireAt(K key, Instant time) {
        return run(Command.of("PEXPIREAT").key(key(key)).arg(time.toEpochMilli()), Replies::toBoolean);
    }

    public Boolean persist(K key) {
        return run(Command.of("PERSIST").key(key(key)), Replies::toBoolean);
    }

    /** Returns the remaining seconds, -1 if the key does not expire, or -2 if it does not exist. */
    public Long getExpire(K key) {
        return run(Command.of("TTL").key(key(key)), Replies::toLong);
    }

    /** Like {@link #getExpire(Object)}, but in the unit. */
    public Long getExpire(K key, TimeUnit unit) {
        return run(Command.of("PTTL").key(key(key)), reply -> {
            Long millis = Replies.toLong(reply);
            return millis == null || millis < 0 ? millis : (Long) unit.convert(millis, TimeUnit.MILLISECONDS);
        });
    }

    /** Returns the type, such as {@code string}, or {@code none} if the key does not exist. */
    public String type(K key) {
        return run(Command.of("TYPE").key(key(key)), Replies::toText);
    }

    public void rename(K oldKey, K newKey) {
        run(Command.of("RENAME").key(key(oldKey)).key(key(newKey)), Replies::isOk);
    }

    public Boolean renameIfAbsent(K oldKey, K newKey) {
        return run(Command.of("RENAMENX").key(key(oldKey)).key(key(newKey)), Replies::toBoolean);
    }

    /**
     * Returns all keys that match a pattern, of the whole cluster if there is one. Stops the server from
     * doing anything else in the meantime, so prefer {@link #scan} for databases with many keys.
     */
    public Set<K> keys(String pattern) {
        requireImmediate("keys()");
        var keys = new LinkedHashSet<K>();
        for (RedisNode node : executor.masters()) {
            keys.addAll(Replies.convert(executor.execute(node, Command.of("KEYS").arg(pattern)),
                    reply -> Replies.toSet(reply, keySerializer)));
        }
        return keys;
    }

    /** Iterates over the keys, of the whole cluster if there is one. */
    public Cursor<K> scan(ScanOptions options) {
        requireImmediate("scan()");
        var sources = new ArrayList<Cursor.Source>();
        for (RedisNode node : executor.masters()) {
            sources.add(cursor -> Replies.convert(
                    executor.execute(node, options.applyTo(Command.of("SCAN").arg(cursor))), reply -> (List<?>) reply));
        }
        return new Cursor<>(sources, elements -> Replies.toList(elements, keySerializer));
    }

    /** Iterates over the elements below a key. */
    <T> Cursor<T> scan(String name, K key, ScanOptions options, Function<List<?>, List<T>> converter) {
        requireImmediate("scan()");
        Cursor.Source source = cursor -> run(options.applyTo(Command.of(name).key(key(key)).arg(cursor)),
                reply -> (List<?>) reply);
        return new Cursor<>(List.of(source), converter);
    }

    private void requireImmediate(String method) {
        if (!runner.isImmediate()) {
            throw new IllegalStateException(method + " cannot be used in a pipeline or transaction");
        }
    }

    // Operations on values

    public ValueOperations<K, V> opsForValue() {
        return new ValueOperations<>(this);
    }

    /** The types must match the serializers for hashes. */
    @SuppressWarnings("unchecked") // As in Spring, the caller chooses the types
    public <HK, HV> HashOperations<K, HK, HV> opsForHash() {
        return new HashOperations<>(this, (RedisSerializer<HK>) hashKeySerializer,
                (RedisSerializer<HV>) hashValueSerializer);
    }

    public ListOperations<K, V> opsForList() {
        return new ListOperations<>(this);
    }

    public SetOperations<K, V> opsForSet() {
        return new SetOperations<>(this);
    }

    public ZSetOperations<K, V> opsForZSet() {
        return new ZSetOperations<>(this);
    }

    // Everything else

    /**
     * Publishes a message. Subscribers receive the messages of one thread on one channel in the same
     * order. Returns how many subscribers have received it, in a cluster only those of one node.
     */
    public Long convertAndSend(String channel, V message) {
        return run(Command.of("PUBLISH").route(channel.getBytes(StandardCharsets.UTF_8)).arg(channel).arg(value(message)), Replies::toLong);
    }

    /** Runs a script. The arguments are converted to strings, unless they are byte arrays. */
    public <T> T execute(RedisScript<T> script, List<K> keys, Object... arguments) {
        if (runner.isImmediate()) {
            try {
                return run(scriptCommand("EVALSHA", script.sha1(), keys, arguments), script::convert);
            } catch (RedisCommandException e) {
                if (!e.getCode().equals("NOSCRIPT")) {
                    throw e;
                }
                // The server does not know the script yet, and has not run anything
            }
        }
        return run(scriptCommand("EVAL", script.script(), keys, arguments), script::convert);
    }

    private Command scriptCommand(String name, String script, List<K> keys, Object... arguments) {
        var command = Command.of(name).arg(script).arg(keys.size()).keys(keys.stream().map(this::key).toList());
        addArguments(command, arguments);
        return command;
    }

    private static void addArguments(Command command, Object... arguments) {
        for (Object argument : arguments) {
            if (argument instanceof byte[] bytes) {
                command.arg(bytes);
            } else {
                command.arg(notNull(argument, "argument").toString());
            }
        }
    }

    /** Commands that would change the connection, which other threads use afterwards. */
    private static final Set<String> FORBIDDEN = Set.of("MULTI", "EXEC", "DISCARD", "WATCH", "UNWATCH", "SUBSCRIBE",
            "PSUBSCRIBE", "SSUBSCRIBE", "UNSUBSCRIBE", "PUNSUBSCRIBE", "SUNSUBSCRIBE", "SELECT", "AUTH", "HELLO", "RESET",
            "QUIT", "MONITOR", "CLIENT", "READONLY", "READWRITE", "ASKING", "SYNC", "PSYNC", "FAILOVER");

    /**
     * Runs a command for which there is no method, such as {@code execute("BITCOUNT", List.of("key"))}.
     * The keys follow the name, and the arguments follow the keys.
     *
     * @return null, String, Long, Double, Boolean, BigInteger, or a List of these
     */
    public Object execute(String name, List<K> keys, Object... arguments) {
        if (FORBIDDEN.contains(name.toUpperCase(Locale.ROOT))) {
            throw new IllegalArgumentException(name + " would change the state of a shared connection");
        }
        var command = Command.of(name).keys(keys.stream().map(this::key).toList());
        addArguments(command, arguments);
        return run(command, Replies::toObject);
    }

    // Transactions and pipelines

    /**
     * Runs several commands of one thread, usually as a transaction:
     *
     * <pre>{@code
     * List<Object> results = template.execute(operations -> {
     *     operations.watch("stock");
     *     int stock = Integer.parseInt(operations.opsForValue().get("stock"));
     *     operations.multi();
     *     operations.opsForValue().set("stock", String.valueOf(stock - 1));
     *     return operations.exec();
     * });
     * }</pre>
     */
    public <T> T execute(SessionCallback<K, V, T> callback) {
        requireImmediate("execute()");
        try (var session = new CommandRunner.Session(executor)) {
            return callback.execute(with(session));
        }
    }

    /**
     * Sends all commands of the callback together, which is faster, but not atomic. Returns their
     * results. While a cluster moves keys, the commands may run in a different order.
     *
     * @throws RedisCommandException if one of the commands has failed. The others were run nevertheless
     */
    public List<Object> executePipelined(SessionCallback<K, V, ?> callback) {
        requireImmediate("executePipelined()");
        var queue = new CommandRunner.Queue();
        callback.execute(with(queue));
        return queue.commands().isEmpty() ? List.of() : queue.convert(executor.pipeline(queue.commands()));
    }

    private CommandRunner.Session session() {
        if (runner instanceof CommandRunner.Session session) {
            return session;
        }
        throw new IllegalStateException("Transactions must run in execute(SessionCallback), and use its parameter");
    }

    /** Makes the following transaction fail if another client changes one of the keys. */
    public void watch(K key) {
        session().watch(List.of(key(key)));
    }

    public void watch(Collection<K> keys) {
        session().watch(keys(keys));
    }

    public void unwatch() {
        session().unwatch();
    }

    /** Starts a transaction. The following commands run together when {@link #exec()} is called. */
    public void multi() {
        session().multi();
    }

    /**
     * Runs the transaction and returns the results of its commands. The list is empty if a watched key
     * has changed, in which case nothing was run.
     */
    public List<Object> exec() {
        return session().exec();
    }

    public void discard() {
        session().discard();
    }
}
