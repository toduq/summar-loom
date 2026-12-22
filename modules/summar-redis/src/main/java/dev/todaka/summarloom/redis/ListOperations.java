package dev.todaka.summarloom.redis;

import java.time.Duration;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

/** Operations on lists. Indexes can be negative to count from the end. */
public final class ListOperations<K, V> {

    private final RedisTemplate<K, V> template;

    ListOperations(RedisTemplate<K, V> template) {
        this.template = template;
    }

    private Command command(String name, K key) {
        return Command.of(name).key(template.key(key));
    }

    private Long push(String name, K key, Collection<? extends V> values) {
        return template.run(command(name, key).args(template.values(values)), Replies::toLong);
    }

    /** Returns the new length. */
    public Long leftPush(K key, V value) {
        return push("LPUSH", key, Arrays.asList(value));
    }

    /** Inserts the values one after another, so that the last one is the first in the list. */
    public Long leftPushAll(K key, Collection<? extends V> values) {
        return push("LPUSH", key, values);
    }

    public Long rightPush(K key, V value) {
        return push("RPUSH", key, Arrays.asList(value));
    }

    public Long rightPushAll(K key, Collection<? extends V> values) {
        return push("RPUSH", key, values);
    }

    /** Returns null if the list is empty. */
    public V leftPop(K key) {
        return template.run(command("LPOP", key), template::toValue);
    }

    /** Removes up to this many elements. Returns null if the list is empty. */
    public List<V> leftPop(K key, long count) {
        return template.run(command("LPOP", key).arg(count), template::toList);
    }

    /**
     * Waits for an element if the list is empty. Occupies a connection meanwhile. Returns null if there
     * is none within the timeout.
     */
    public V leftPop(K key, Duration timeout) {
        return blockingPop("BLPOP", key, timeout);
    }

    public V rightPop(K key) {
        return template.run(command("RPOP", key), template::toValue);
    }

    public List<V> rightPop(K key, long count) {
        return template.run(command("RPOP", key).arg(count), template::toList);
    }

    public V rightPop(K key, Duration timeout) {
        return blockingPop("BRPOP", key, timeout);
    }

    /** The reply consists of the key and the value. */
    private V blockingPop(String name, K key, Duration timeout) {
        return template.run(command(name, key).arg(RedisTemplate.millis(timeout) / 1000.0).blocking(timeout),
                reply -> reply == null ? null : template.toValue(((List<?>) reply).get(1)));
    }

    /** Moves the first or last element of a list to the beginning or end of another. */
    public V move(K source, Direction from, K destination, Direction to) {
        return template.run(command("LMOVE", source).key(template.key(destination)).arg(from.name()).arg(to.name()),
                template::toValue);
    }

    public enum Direction { LEFT, RIGHT }

    /** Returns the elements from the first to the last index, including both. */
    public List<V> range(K key, long start, long end) {
        return template.run(command("LRANGE", key).arg(start).arg(end), template::toList);
    }

    /** Removes all other elements. */
    public void trim(K key, long start, long end) {
        template.run(command("LTRIM", key).arg(start).arg(end), Replies::isOk);
    }

    public Long size(K key) {
        return template.run(command("LLEN", key), Replies::toLong);
    }

    public V index(K key, long index) {
        return template.run(command("LINDEX", key).arg(index), template::toValue);
    }

    public void set(K key, long index, V value) {
        template.run(command("LSET", key).arg(index).arg(template.value(value)), Replies::isOk);
    }

    /**
     * Removes elements that are equal to the value.
     *
     * @param count how many from the beginning, or from the end if negative, or 0 for all
     */
    public Long remove(K key, long count, V value) {
        return template.run(command("LREM", key).arg(count).arg(template.value(value)), Replies::toLong);
    }
}
