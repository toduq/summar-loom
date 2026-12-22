package dev.todaka.summarloom.redis;

/** The server has refused a command. */
public class RedisCommandException extends RedisException {

    private final String code;

    RedisCommandException(RedisError error) {
        super(error.message(), null);
        this.code = error.code();
    }

    /** Returns the first word of the error, such as WRONGTYPE or ERR. */
    public String getCode() {
        return code;
    }
}
