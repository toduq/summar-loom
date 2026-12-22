package dev.todaka.summarloom.redis;

import dev.todaka.summarloom.redis.RespReader.MalformedReplyException;
import dev.todaka.summarloom.redis.RespReader.MapReply;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Converts replies to the types of the public methods. All methods return null for null. */
final class Replies {

    private Replies() {}

    /** Converts the reply. Fails if it is an error, or not of the expected kind. */
    static <T> T convert(Object reply, Function<Object, T> converter) {
        if (reply instanceof RedisError error) {
            throw new RedisCommandException(error);
        }
        try {
            return converter.apply(reply);
        } catch (ClassCastException e) {
            throw new RedisException("Unexpected type of a reply", e);
        }
    }

    static Long toLong(Object reply) {
        return (Long) reply;
    }

    /** For commands that return 1 or 0. */
    static Boolean toBoolean(Object reply) {
        return switch (reply) {
            case null -> null;
            case Boolean flag -> flag;
            default -> (Long) reply != 0;
        };
    }

    /** For commands that return OK, or nothing if a condition was not fulfilled. */
    static Boolean isOk(Object reply) {
        return reply != null;
    }

    static Double toDouble(Object reply) {
        try {
            return switch (reply) {
                case null -> null;
                case Double number -> number;
                case Long number -> number.doubleValue();
                default -> RespReader.decimal(new String((byte[]) reply, StandardCharsets.US_ASCII));
            };
        } catch (MalformedReplyException e) {
            throw new RedisException(e.getMessage(), e);
        }
    }

    static String toText(Object reply) {
        return switch (reply) {
            case null -> null;
            case String text -> text;
            default -> new String((byte[]) reply, StandardCharsets.UTF_8);
        };
    }

    static <T> T toValue(Object reply, RedisSerializer<T> serializer) {
        return reply == null ? null : serializer.deserialize((byte[]) reply);
    }

    static <T> List<T> toList(Object reply, RedisSerializer<T> serializer) {
        if (reply == null) {
            return null;
        }
        var values = new ArrayList<T>();
        for (Object element : (List<?>) reply) {
            values.add(toValue(element, serializer));
        }
        return values;
    }

    static <T> Set<T> toSet(Object reply, RedisSerializer<T> serializer) {
        return reply == null ? null : new LinkedHashSet<>(toList(reply, serializer));
    }

    static <K, V> Map<K, V> toMap(Object reply, RedisSerializer<K> keys, RedisSerializer<V> values) {
        if (reply == null) {
            return null;
        }
        List<?> entries = reply instanceof MapReply map ? map.entries() : (List<?>) reply;
        var result = new LinkedHashMap<K, V>();
        for (int i = 0; i + 1 < entries.size(); i += 2) {
            result.put(toValue(entries.get(i), keys), toValue(entries.get(i + 1), values));
        }
        return result;
    }

    /** Converts pairs of a member and its score. */
    static <T> Set<TypedTuple<T>> toTuples(Object reply, RedisSerializer<T> serializer) {
        if (reply == null) {
            return null;
        }
        var tuples = new LinkedHashSet<TypedTuple<T>>();
        for (Object element : (List<?>) reply) {
            var pair = (List<?>) element;
            tuples.add(new TypedTuple<>(toValue(pair.get(0), serializer), toDouble(pair.get(1))));
        }
        return tuples;
    }

    /** Converts the reply of a script or an arbitrary command: strings to String, and maps to lists. */
    static Object toObject(Object reply) {
        return switch (reply) {
            case byte[] bytes -> new String(bytes, StandardCharsets.UTF_8);
            case List<?> list -> {
                var converted = new ArrayList<>();
                list.forEach(element -> converted.add(toObject(element)));
                yield converted;
            }
            case MapReply map -> toObject(map.entries());
            case RedisError error -> throw new RedisCommandException(error);
            case null, default -> reply;
        };
    }
}
