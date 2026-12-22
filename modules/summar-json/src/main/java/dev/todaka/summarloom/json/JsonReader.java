package dev.todaka.summarloom.json;

import dev.todaka.summarloom.core.Types;
import dev.todaka.summarloom.json.JsonValue.JsonArray;
import dev.todaka.summarloom.json.JsonValue.JsonBoolean;
import dev.todaka.summarloom.json.JsonValue.JsonNull;
import dev.todaka.summarloom.json.JsonValue.JsonNumber;
import dev.todaka.summarloom.json.JsonValue.JsonObject;
import dev.todaka.summarloom.json.JsonValue.JsonString;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/** Converts JSON values to Java objects. The target type always comes from the caller, never from the input. */
final class JsonReader {

    /** Guards against inputs such as 1e1000000000, whose integer form would exhaust the memory. */
    private static final int MAX_INTEGER_DIGITS = 1000;

    /** Types read from a JSON string. */
    static final Map<Class<?>, Function<String, Object>> SCALARS = Map.ofEntries(
            Map.entry(UUID.class, UUID::fromString),
            Map.entry(URI.class, URI::create),
            Map.entry(Instant.class, Instant::parse),
            Map.entry(LocalDate.class, LocalDate::parse),
            Map.entry(LocalTime.class, LocalTime::parse),
            Map.entry(LocalDateTime.class, LocalDateTime::parse),
            Map.entry(OffsetDateTime.class, OffsetDateTime::parse),
            Map.entry(ZonedDateTime.class, ZonedDateTime::parse),
            Map.entry(ZoneId.class, ZoneId::of),
            Map.entry(Duration.class, Duration::parse));

    private JsonReader() {}

    static Object read(JsonValue json, Type type, String path) {
        Class<?> raw = Types.raw(type);
        if (JsonValue.class.isAssignableFrom(raw)) {
            if (!raw.isInstance(json)) {
                throw mismatch(path, raw, json);
            }
            return json;
        }
        if (raw == Optional.class) {
            return Optional.ofNullable(read(json, Types.argument(type, Optional.class, 0), path));
        }
        if (json instanceof JsonNull) {
            return defaultValue(raw);
        }
        if (raw == Object.class) {
            return natural(json);
        }
        return switch (json) {
            case JsonString string -> readString(string.value(), raw, path);
            case JsonNumber number -> readNumber(number, raw, path);
            case JsonBoolean bool when raw == boolean.class || raw == Boolean.class -> bool.value();
            case JsonArray array -> readArray(array, type, raw, path);
            case JsonObject object when Map.class.isAssignableFrom(raw) -> readMap(object, type, raw, path);
            case JsonObject object when !isScalar(raw) -> readBean(object, type, raw, path);
            default -> throw mismatch(path, raw, json);
        };
    }

    private static boolean isScalar(Class<?> type) {
        return type.isPrimitive() || type.isArray() || type.isEnum() || type.getName().startsWith("java.");
    }

    static Object defaultValue(Class<?> type) {
        return type.isPrimitive() ? Array.get(Array.newInstance(type, 1), 0) : null;
    }

    private static Object natural(JsonValue json) {
        return switch (json) {
            case JsonNull _ -> null;
            case JsonString string -> string.value();
            case JsonBoolean bool -> bool.value();
            case JsonNumber number -> {
                BigDecimal value = number.value();
                if (value.scale() != 0) {
                    yield value.doubleValue();
                }
                BigInteger integer = value.toBigInteger();
                yield integer.bitLength() < 32 ? (Object) integer.intValue()
                        : integer.bitLength() < 64 ? (Object) integer.longValue() : integer;
            }
            case JsonArray array -> {
                var list = new ArrayList<Object>();
                array.elements().forEach(element -> list.add(natural(element)));
                yield list;
            }
            case JsonObject object -> {
                var map = new LinkedHashMap<String, Object>();
                object.members().forEach((name, value) -> map.put(name, natural(value)));
                yield map;
            }
        };
    }

    private static Object readString(String value, Class<?> raw, String path) {
        if (raw == String.class || raw == CharSequence.class) {
            return value;
        }
        try {
            if (raw.isEnum()) {
                return enumConstant(raw, value);
            }
            if (raw == byte[].class) {
                return Base64.getDecoder().decode(value);
            }
            if ((raw == char.class || raw == Character.class) && value.length() == 1) {
                return value.charAt(0);
            }
            Function<String, Object> scalar = SCALARS.get(raw);
            if (scalar != null) {
                return scalar.apply(value);
            }
        } catch (RuntimeException e) {
            throw new JsonException(at(path) + "Invalid value for " + raw.getSimpleName(), e);
        }
        throw mismatch(path, raw, new JsonString(value));
    }

    private static Object enumConstant(Class<?> type, String name) {
        for (Object constant : type.getEnumConstants()) {
            if (((Enum<?>) constant).name().equals(name)) {
                return constant;
            }
        }
        throw new IllegalArgumentException("No such constant in " + type.getName());
    }

    private static Object readNumber(JsonNumber json, Class<?> raw, String path) {
        BigDecimal value = json.value();
        try {
            if (raw == int.class || raw == Integer.class) {
                return toInteger(value).intValueExact();
            } else if (raw == long.class || raw == Long.class) {
                return toInteger(value).longValueExact();
            } else if (raw == double.class || raw == Double.class) {
                return value.doubleValue();
            } else if (raw == BigDecimal.class || raw == Number.class) {
                return value;
            } else if (raw == BigInteger.class) {
                return toInteger(value);
            } else if (raw == float.class || raw == Float.class) {
                return value.floatValue();
            } else if (raw == short.class || raw == Short.class) {
                return toInteger(value).shortValueExact();
            } else if (raw == byte.class || raw == Byte.class) {
                return toInteger(value).byteValueExact();
            }
        } catch (ArithmeticException e) {
            throw new JsonException(at(path) + "Number does not fit in " + raw.getSimpleName(), e);
        }
        throw mismatch(path, raw, json);
    }

    private static BigInteger toInteger(BigDecimal value) {
        if (value.signum() != 0 && Math.abs((long) value.scale()) > MAX_INTEGER_DIGITS) {
            throw new ArithmeticException("Exponent is too large");
        }
        return value.signum() == 0 ? BigInteger.ZERO : value.toBigIntegerExact();
    }

    private static Object readArray(JsonArray json, Type type, Class<?> raw, String path) {
        List<JsonValue> elements = json.elements();
        if (raw.isArray() && raw != byte[].class) {
            Type elementType = type instanceof java.lang.reflect.GenericArrayType generic
                    ? generic.getGenericComponentType() : raw.getComponentType();
            Object array = Array.newInstance(raw.getComponentType(), elements.size());
            for (int i = 0; i < elements.size(); i++) {
                Array.set(array, i, read(elements.get(i), elementType, path + "[" + i + "]"));
            }
            return array;
        }
        Collection<Object> collection;
        if (raw.isAssignableFrom(ArrayList.class)) {
            collection = new ArrayList<>();
        } else if (raw.isAssignableFrom(LinkedHashSet.class) && Set.class.isAssignableFrom(raw)) {
            collection = new LinkedHashSet<>();
        } else {
            throw mismatch(path, raw, json);
        }
        Type elementType = Types.argument(type, Iterable.class, 0);
        for (int i = 0; i < elements.size(); i++) {
            collection.add(read(elements.get(i), elementType, path + "[" + i + "]"));
        }
        return collection;
    }

    private static Object readMap(JsonObject json, Type type, Class<?> raw, String path) {
        if (!raw.isAssignableFrom(LinkedHashMap.class)) {
            throw mismatch(path, raw, json);
        }
        Type keyType = Types.argument(type, Map.class, 0);
        Type valueType = Types.argument(type, Map.class, 1);
        var map = new LinkedHashMap<Object, Object>();
        json.members().forEach((name, value) -> {
            String child = child(path, name);
            map.put(readKey(name, Types.raw(keyType), child), read(value, valueType, child));
        });
        return map;
    }

    private static Object readKey(String name, Class<?> type, String path) {
        if (type == Object.class) {
            return name;
        }
        if (type == Integer.class || type == Long.class) {
            try {
                return type == Integer.class ? (Object) Integer.valueOf(name) : (Object) Long.valueOf(name);
            } catch (NumberFormatException e) {
                throw new JsonException(at(path) + "Invalid key", e);
            }
        }
        return readString(name, type, path);
    }

    private static Object readBean(JsonObject json, Type type, Class<?> raw, String path) {
        BeanModel model = BeanModel.of(raw);
        if (model.constructor() == null) {
            throw new JsonException(at(path) + "Cannot create " + raw.getName()
                    + ": it must be a record or have a no-argument constructor");
        }
        try {
            if (raw.isRecord()) {
                var arguments = new Object[model.properties().size()];
                for (BeanModel.Property property : model.properties()) {
                    JsonValue value = property.ignored() ? null : json.members().get(property.name());
                    arguments[property.index()] = read(value == null ? new JsonNull() : value,
                            Types.resolve(property.type(), type), child(path, property.name()));
                }
                return model.constructor().newInstance(arguments);
            }
            Object bean = model.constructor().newInstance();
            for (BeanModel.Property property : model.properties()) {
                JsonValue value = json.members().get(property.name());
                if (value != null && property.setter() != null && !property.ignored()) {
                    property.setter().invoke(bean,
                            read(value, Types.resolve(property.type(), type), child(path, property.name())));
                }
            }
            return bean;
        } catch (InvocationTargetException e) {
            throw new JsonException(at(path) + "Cannot create " + raw.getSimpleName(), e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new JsonException(at(path) + "Cannot create " + raw.getSimpleName(), e);
        }
    }

    private static String child(String path, String name) {
        return path.isEmpty() ? name : path + "." + name;
    }

    private static String at(String path) {
        return path.isEmpty() ? "" : path + ": ";
    }

    private static JsonException mismatch(String path, Class<?> expected, JsonValue actual) {
        String kind = actual.getClass().getSimpleName().substring("Json".length()).toLowerCase(java.util.Locale.ROOT);
        return new JsonException(at(path) + "Cannot read " + expected.getSimpleName() + " from " + kind);
    }
}
