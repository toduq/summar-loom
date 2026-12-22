package dev.todaka.summarloom.redis;

/** The server has not replied in time. It may or may not have run the command. */
public class RedisCommandTimeoutException extends RedisConnectionFailureException {
    public RedisCommandTimeoutException(String message, Throwable cause) {
        super(message, cause);
    }
}
