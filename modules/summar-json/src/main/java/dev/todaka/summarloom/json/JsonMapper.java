package dev.todaka.summarloom.json;

import java.lang.reflect.Type;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;

/**
 * Converts between JSON and Java objects. Instances are immutable and safe to share.
 *
 * <p>Records are created through their canonical constructor, other classes through a no-argument
 * constructor and setters. Unknown properties are ignored, and missing ones become null or zero.
 */
public final class JsonMapper {

    private static final int DEFAULT_MAX_DEPTH = 500;

    private final int maxDepth;

    public JsonMapper() {
        this(DEFAULT_MAX_DEPTH);
    }

    /** Creates a mapper that rejects documents nested deeper than the limit. */
    public JsonMapper(int maxDepth) {
        this.maxDepth = maxDepth;
    }

    public <T> T readValue(String json, Class<T> type) {
        return cast(readValue(json, (Type) type));
    }

    public Object readValue(String json, Type type) {
        return JsonReader.read(JsonParser.parse(json, maxDepth), type, "");
    }

    public <T> T readValue(byte[] json, Class<T> type) {
        return cast(readValue(json, (Type) type));
    }

    /** Reads UTF-8 encoded JSON. */
    public Object readValue(byte[] json, Type type) {
        try {
            return readValue(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(json)).toString(), type);
        } catch (CharacterCodingException e) {
            throw new JsonException("Input is not valid UTF-8", e);
        }
    }

    public JsonValue readTree(String json) {
        return JsonParser.parse(json, maxDepth);
    }

    public String writeValueAsString(Object value) {
        return JsonWriter.write(value, maxDepth);
    }

    public byte[] writeValueAsBytes(Object value) {
        return writeValueAsString(value).getBytes(StandardCharsets.UTF_8);
    }

    @SuppressWarnings("unchecked") // Primitive classes make Class.cast unusable here
    private static <T> T cast(Object value) {
        return (T) value;
    }
}
