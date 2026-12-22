package dev.todaka.summarloom.redis;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Operations on hashes, which are maps below one key. */
public final class HashOperations<K, HK, HV> {

    private final RedisTemplate<K, ?> template;
    private final RedisSerializer<HK> keySerializer;
    private final RedisSerializer<HV> valueSerializer;

    HashOperations(RedisTemplate<K, ?> template, RedisSerializer<HK> keySerializer, RedisSerializer<HV> valueSerializer) {
        this.template = template;
        this.keySerializer = keySerializer;
        this.valueSerializer = valueSerializer;
    }

    private Command command(String name, K key) {
        return Command.of(name).key(template.key(key));
    }

    private byte[] hashKey(HK hashKey) {
        return keySerializer.serialize(RedisTemplate.notNull(hashKey, "hash key"));
    }

    private byte[] hashValue(HV value) {
        return valueSerializer.serialize(RedisTemplate.notNull(value, "value"));
    }

    /** Returns null if the entry does not exist. */
    public HV get(K key, HK hashKey) {
        return template.run(command("HGET", key).arg(hashKey(hashKey)), reply -> Replies.toValue(reply, valueSerializer));
    }

    /** Returns the values in the order of the keys, with null for entries that do not exist. */
    public List<HV> multiGet(K key, Collection<HK> hashKeys) {
        return template.run(command("HMGET", key).args(hashKeys.stream().map(this::hashKey).toList()),
                reply -> Replies.toList(reply, valueSerializer));
    }

    public void put(K key, HK hashKey, HV value) {
        template.run(command("HSET", key).arg(hashKey(hashKey)).arg(hashValue(value)), Replies::toLong);
    }

    public void putAll(K key, Map<? extends HK, ? extends HV> entries) {
        if (entries.isEmpty()) {
            return;
        }
        var command = command("HSET", key);
        entries.forEach((hashKey, value) -> command.arg(hashKey(hashKey)).arg(hashValue(value)));
        template.run(command, Replies::toLong);
    }

    /** Returns false if the entry exists, without changing it. */
    public Boolean putIfAbsent(K key, HK hashKey, HV value) {
        return template.run(command("HSETNX", key).arg(hashKey(hashKey)).arg(hashValue(value)), Replies::toBoolean);
    }

    /** Returns how many entries existed. */
    @SafeVarargs
    @SuppressWarnings("varargs") // The array is only read
    public final Long delete(K key, HK... hashKeys) {
        return template.run(command("HDEL", key).args(java.util.Arrays.stream(hashKeys).map(this::hashKey).toList()),
                Replies::toLong);
    }

    public Boolean hasKey(K key, HK hashKey) {
        return template.run(command("HEXISTS", key).arg(hashKey(hashKey)), Replies::toBoolean);
    }

    public Map<HK, HV> entries(K key) {
        return template.run(command("HGETALL", key), reply -> Replies.toMap(reply, keySerializer, valueSerializer));
    }

    public Set<HK> keys(K key) {
        return template.run(command("HKEYS", key), reply -> Replies.toSet(reply, keySerializer));
    }

    public List<HV> values(K key) {
        return template.run(command("HVALS", key), reply -> Replies.toList(reply, valueSerializer));
    }

    public Long size(K key) {
        return template.run(command("HLEN", key), Replies::toLong);
    }

    public Long increment(K key, HK hashKey, long delta) {
        return template.run(command("HINCRBY", key).arg(hashKey(hashKey)).arg(delta), Replies::toLong);
    }

    public Double increment(K key, HK hashKey, double delta) {
        return template.run(command("HINCRBYFLOAT", key).arg(hashKey(hashKey)).arg(delta), Replies::toDouble);
    }

    public Cursor<Map.Entry<HK, HV>> scan(K key, ScanOptions options) {
        return template.scan("HSCAN", key, options, elements -> new ArrayList<>(
                Replies.toMap(elements, keySerializer, valueSerializer).entrySet()));
    }
}
