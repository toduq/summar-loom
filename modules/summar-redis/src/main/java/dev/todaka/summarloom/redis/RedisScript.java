package dev.todaka.summarloom.redis;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/**
 * A script in Lua, which the server runs without interruption.
 *
 * @param resultType Long, String, Boolean, List, or Object
 * @param sha1 the name under which the server remembers the script
 */
public record RedisScript<T>(String script, Class<T> resultType, String sha1) {

    public RedisScript {
        if (!List.of(Long.class, String.class, Boolean.class, List.class, Object.class).contains(resultType)) {
            throw new IllegalArgumentException("Unsupported result type " + resultType.getName());
        }
    }

    public static <T> RedisScript<T> of(String script, Class<T> resultType) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1").digest(script.getBytes(StandardCharsets.UTF_8));
            return new RedisScript<>(script, resultType, HexFormat.of().formatHex(digest));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    T convert(Object reply) {
        Object value = Replies.toObject(reply);
        return resultType.cast(resultType == Boolean.class && !(value instanceof Boolean)
                ? (Object) (value != null && !value.equals(0L)) : value);
    }
}
