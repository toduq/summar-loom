package dev.todaka.summarloom.redis;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Set;

/** Operations on sets. */
public final class SetOperations<K, V> {

    private final RedisTemplate<K, V> template;

    SetOperations(RedisTemplate<K, V> template) {
        this.template = template;
    }

    private Command command(String name, K key) {
        return Command.of(name).key(template.key(key));
    }

    /** Returns how many members are new. */
    @SafeVarargs
    @SuppressWarnings("varargs") // The array is only read
    public final Long add(K key, V... values) {
        return template.run(command("SADD", key).args(template.values(Arrays.asList(values))), Replies::toLong);
    }

    /** Returns how many members existed. */
    @SafeVarargs
    @SuppressWarnings("varargs") // The array is only read
    public final Long remove(K key, V... values) {
        return template.run(command("SREM", key).args(template.values(Arrays.asList(values))), Replies::toLong);
    }

    public Set<V> members(K key) {
        return template.run(command("SMEMBERS", key), template::toSet);
    }

    public Boolean isMember(K key, V value) {
        return template.run(command("SISMEMBER", key).arg(template.value(value)), Replies::toBoolean);
    }

    public Long size(K key) {
        return template.run(command("SCARD", key), Replies::toLong);
    }

    /** Removes and returns a random member, or returns null. */
    public V pop(K key) {
        return template.run(command("SPOP", key), template::toValue);
    }

    public V randomMember(K key) {
        return template.run(command("SRANDMEMBER", key), template::toValue);
    }

    public Boolean move(K source, V value, K destination) {
        return template.run(command("SMOVE", source).key(template.key(destination)).arg(template.value(value)),
                Replies::toBoolean);
    }

    public Set<V> intersect(Collection<K> keys) {
        return template.run(Command.of("SINTER").keys(template.keys(keys)), template::toSet);
    }

    public Set<V> union(Collection<K> keys) {
        return template.run(Command.of("SUNION").keys(template.keys(keys)), template::toSet);
    }

    /** Returns the members of the first set that are in none of the others. */
    public Set<V> difference(List<K> keys) {
        return template.run(Command.of("SDIFF").keys(template.keys(keys)), template::toSet);
    }

    public Cursor<V> scan(K key, ScanOptions options) {
        return template.scan("SSCAN", key, options, template::toList);
    }
}
