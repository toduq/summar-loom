package dev.todaka.summarloom.json;

import java.lang.reflect.Array;
import java.util.Base64;
import java.util.Iterator;
import java.util.Map;
import java.util.Optional;

/** Writes Java objects as JSON text. */
final class JsonWriter {

    private static final String HEX = "0123456789abcdef";

    private final StringBuilder out = new StringBuilder();
    private final int maxDepth;

    private JsonWriter(int maxDepth) {
        this.maxDepth = maxDepth;
    }

    static String write(Object value, int maxDepth) {
        var writer = new JsonWriter(maxDepth);
        writer.value(value, 0);
        return writer.out.toString();
    }

    private void value(Object value, int depth) {
        if (depth > maxDepth) {
            throw new JsonException("Nesting is deeper than " + maxDepth + "; is there a circular reference?");
        }
        switch (value) {
            case null -> out.append("null");
            case CharSequence s -> string(s);
            case Boolean b -> out.append(b.booleanValue());
            case Double d when !Double.isFinite(d) -> string(d.toString());
            case Float f when !Float.isFinite(f) -> string(f.toString());
            case Number n -> out.append(n);
            case Character c -> string(c.toString());
            case Enum<?> e -> string(e.name());
            case Optional<?> o -> value(o.orElse(null), depth);
            case JsonValue json -> tree(json, depth);
            case byte[] bytes -> string(Base64.getEncoder().encodeToString(bytes));
            case Map<?, ?> map -> map(map, depth);
            case Iterable<?> iterable when !isScalar(value) -> iterable(iterable.iterator(), depth);
            case Object array when array.getClass().isArray() -> array(array, depth);
            case Object scalar when isScalar(scalar) -> string(scalar.toString());
            default -> bean(value, depth);
        }
    }

    private static boolean isScalar(Object value) {
        // ZoneId is the only one whose instances have a different class
        return JsonReader.SCALARS.containsKey(value.getClass()) || value instanceof java.time.ZoneId;
    }

    private void tree(JsonValue json, int depth) {
        switch (json) {
            case JsonValue.JsonNull _ -> out.append("null");
            case JsonValue.JsonString string -> string(string.value());
            case JsonValue.JsonNumber number -> out.append(number.value());
            case JsonValue.JsonBoolean bool -> out.append(bool.value());
            case JsonValue.JsonArray array -> iterable(array.elements().iterator(), depth);
            case JsonValue.JsonObject object -> map(object.members(), depth);
        }
    }

    private void map(Map<?, ?> map, int depth) {
        out.append('{');
        boolean first = true;
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            Object key = entry.getKey();
            if (key == null) {
                throw new JsonException("Map keys must not be null");
            }
            name(key instanceof Enum<?> e ? e.name() : key.toString(), first);
            value(entry.getValue(), depth + 1);
            first = false;
        }
        out.append('}');
    }

    private void iterable(Iterator<?> elements, int depth) {
        out.append('[');
        while (elements.hasNext()) {
            value(elements.next(), depth + 1);
            if (elements.hasNext()) {
                out.append(',');
            }
        }
        out.append(']');
    }

    private void array(Object array, int depth) {
        out.append('[');
        for (int i = 0; i < Array.getLength(array); i++) {
            if (i > 0) {
                out.append(',');
            }
            value(Array.get(array, i), depth + 1);
        }
        out.append(']');
    }

    private void bean(Object bean, int depth) {
        BeanModel model = BeanModel.of(bean.getClass());
        var properties = model.readable();
        if (properties.isEmpty() && !bean.getClass().isRecord()) {
            throw new JsonException("No JSON properties found in " + bean.getClass().getName());
        }
        out.append('{');
        boolean first = true;
        for (BeanModel.Property property : properties) {
            Object value = property.get(bean);
            if (model.omitNulls() && (value == null || value.equals(Optional.empty()))) {
                continue;
            }
            name(property.name(), first);
            value(value, depth + 1);
            first = false;
        }
        out.append('}');
    }

    private void name(String name, boolean first) {
        if (!first) {
            out.append(',');
        }
        string(name);
        out.append(':');
    }

    private void string(CharSequence value) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < ' ') {
                        out.append("\\u00").append(HEX.charAt(c >> 4)).append(HEX.charAt(c & 15));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }
}
