package dev.todaka.summarloom.redis;

import dev.todaka.summarloom.json.JsonMapper;
import java.nio.charset.StandardCharsets;

/** Converts keys and values to bytes and back. Neither method is called with null. */
public interface RedisSerializer<T> {

    byte[] serialize(T value);

    T deserialize(byte[] bytes);

    static RedisSerializer<String> string() {
        return new RedisSerializer<>() {
            @Override
            public byte[] serialize(String value) {
                return value.getBytes(StandardCharsets.UTF_8);
            }

            @Override
            public String deserialize(byte[] bytes) {
                return new String(bytes, StandardCharsets.UTF_8);
            }
        };
    }

    static RedisSerializer<byte[]> byteArray() {
        return new RedisSerializer<>() {
            @Override
            public byte[] serialize(byte[] value) {
                return value;
            }

            @Override
            public byte[] deserialize(byte[] bytes) {
                return bytes;
            }
        };
    }

    /** Stores values as JSON. The type is fixed, so that the stored data cannot choose which class to create. */
    static <T> RedisSerializer<T> json(Class<T> type) {
        return json(type, new JsonMapper());
    }

    static <T> RedisSerializer<T> json(Class<T> type, JsonMapper mapper) {
        return new RedisSerializer<>() {
            @Override
            public byte[] serialize(T value) {
                return mapper.writeValueAsBytes(value);
            }

            @Override
            public T deserialize(byte[] bytes) {
                return mapper.readValue(bytes, type);
            }
        };
    }
}
