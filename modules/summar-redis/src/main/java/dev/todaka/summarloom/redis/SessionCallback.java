package dev.todaka.summarloom.redis;

/** Several commands that belong together, as a transaction or pipeline. */
@FunctionalInterface
public interface SessionCallback<K, V, T> {

    /** @param operations must be used instead of the original template */
    T execute(RedisTemplate<K, V> operations);
}
