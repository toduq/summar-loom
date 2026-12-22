package dev.todaka.summarloom.json;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** A JSON document held in memory. */
public sealed interface JsonValue {

    record JsonObject(Map<String, JsonValue> members) implements JsonValue {}

    record JsonArray(List<JsonValue> elements) implements JsonValue {}

    record JsonString(String value) implements JsonValue {}

    /** A number, kept as {@link BigDecimal} so that no precision is lost. */
    record JsonNumber(BigDecimal value) implements JsonValue {}

    record JsonBoolean(boolean value) implements JsonValue {}

    record JsonNull() implements JsonValue {}
}
