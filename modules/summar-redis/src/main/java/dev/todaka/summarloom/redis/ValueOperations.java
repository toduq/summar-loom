package dev.todaka.summarloom.redis;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Operations on single values. */
public final class ValueOperations<K, V> {

    private final RedisTemplate<K, V> template;

    ValueOperations(RedisTemplate<K, V> template) {
        this.template = template;
    }

    private Command command(String name, K key) {
        return Command.of(name).key(template.key(key));
    }

    public void set(K key, V value) {
        template.run(command("SET", key).arg(template.value(value)), Replies::isOk);
    }

    /** Sets a value that expires. */
    public void set(K key, V value, Duration timeout) {
        template.run(command("SET", key).arg(template.value(value)).arg("PX").arg(RedisTemplate.millis(timeout)),
                Replies::isOk);
    }

    public void set(K key, V value, long timeout, TimeUnit unit) {
        set(key, value, Duration.of(timeout, unit.toChronoUnit()));
    }

    /** Returns false if the key exists, without changing it. */
    public Boolean setIfAbsent(K key, V value) {
        return template.run(command("SET", key).arg(template.value(value)).arg("NX"), Replies::isOk);
    }

    public Boolean setIfAbsent(K key, V value, Duration timeout) {
        return template.run(command("SET", key).arg(template.value(value)).arg("NX").arg("PX")
                .arg(RedisTemplate.millis(timeout)), Replies::isOk);
    }

    /** Returns false if the key does not exist, without creating it. */
    public Boolean setIfPresent(K key, V value) {
        return template.run(command("SET", key).arg(template.value(value)).arg("XX"), Replies::isOk);
    }

    public Boolean setIfPresent(K key, V value, Duration timeout) {
        return template.run(command("SET", key).arg(template.value(value)).arg("XX").arg("PX")
                .arg(RedisTemplate.millis(timeout)), Replies::isOk);
    }

    /** Returns null if the key does not exist. */
    public V get(K key) {
        return template.run(command("GET", key), template::toValue);
    }

    public V getAndSet(K key, V value) {
        return template.run(command("SET", key).arg(template.value(value)).arg("GET"), template::toValue);
    }

    public V getAndDelete(K key) {
        return template.run(command("GETDEL", key), template::toValue);
    }

    public V getAndExpire(K key, Duration timeout) {
        return template.run(command("GETEX", key).arg("PX").arg(RedisTemplate.millis(timeout)), template::toValue);
    }

    public V getAndPersist(K key) {
        return template.run(command("GETEX", key).arg("PERSIST"), template::toValue);
    }

    public Long increment(K key) {
        return increment(key, 1L);
    }

    public Long increment(K key, long delta) {
        return template.run(command("INCRBY", key).arg(delta), Replies::toLong);
    }

    public Double increment(K key, double delta) {
        return template.run(command("INCRBYFLOAT", key).arg(delta), Replies::toDouble);
    }

    public Long decrement(K key) {
        return decrement(key, 1L);
    }

    public Long decrement(K key, long delta) {
        return template.run(command("DECRBY", key).arg(delta), Replies::toLong);
    }

    /** Returns the new length in bytes. */
    public Long append(K key, V value) {
        return template.run(command("APPEND", key).arg(template.value(value)), Replies::toLong);
    }

    /** Returns the length in bytes. */
    public Long size(K key) {
        return template.run(command("STRLEN", key), Replies::toLong);
    }

    /**
     * Returns the values in the order of the keys, with null for keys that do not exist. In a cluster,
     * the keys can belong to different slots, but are then not read at the same moment.
     */
    public List<V> multiGet(Collection<K> keys) {
        List<byte[]> serialized = template.keys(keys);
        var parts = template.runForGroups(serialized,
                indexes -> Command.of("MGET").keys(indexes.stream().map(serialized::get).toList()),
                template::toList, template::toList);
        if (parts == null) {
            return null;
        }
        var values = new ArrayList<V>(Collections.nCopies(serialized.size(), null));
        for (var part : parts) {
            for (int i = 0; i < part.indexes().size(); i++) {
                values.set(part.indexes().get(i), part.reply().get(i));
            }
        }
        return values;
    }

    /** Sets several values. In a cluster, the keys can belong to different slots, but are then not set at once. */
    public void multiSet(Map<K, V> values) {
        var entries = List.copyOf(values.entrySet());
        List<byte[]> keys = template.keys(entries.stream().map(Map.Entry::getKey).toList());
        template.runForGroups(keys, indexes -> {
            var command = Command.of("MSET");
            indexes.forEach(i -> command.key(keys.get(i)).arg(template.value(entries.get(i).getValue())));
            return command;
        }, Replies::isOk, Replies::isOk);
    }

    /** Sets all values, or none if one of the keys exists. */
    public Boolean multiSetIfAbsent(Map<K, V> values) {
        var command = Command.of("MSETNX");
        values.forEach((key, value) -> command.key(template.key(key)).arg(template.value(value)));
        return template.run(command, Replies::toBoolean);
    }
}
