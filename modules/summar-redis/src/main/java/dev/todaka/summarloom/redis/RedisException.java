package dev.todaka.summarloom.redis;

/** An error while accessing Redis. */
public class RedisException extends RuntimeException {
    public RedisException(String message, Throwable cause) {
        super(message, cause);
    }
}
