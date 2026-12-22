package dev.todaka.summarloom.redis;

/** A template for keys and values that are strings. */
public final class StringRedisTemplate extends RedisTemplate<String, String> {

    public StringRedisTemplate(RedisConnectionFactory factory) {
        super(factory, RedisSerializer.string(), RedisSerializer.string());
    }
}
