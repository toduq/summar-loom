package dev.todaka.summarloom.redis;

/**
 * No connection could be opened, or it was lost. If it was lost while waiting for a reply, the server
 * may or may not have run the command. The message tells which of these has happened.
 */
public class RedisConnectionFailureException extends RedisException {
    public RedisConnectionFailureException(String message, Throwable cause) {
        super(message, cause);
    }
}
