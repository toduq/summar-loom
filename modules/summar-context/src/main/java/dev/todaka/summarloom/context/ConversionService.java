package dev.todaka.summarloom.context;

import dev.todaka.summarloom.core.Types;
import java.lang.reflect.Array;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.Charset;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Converts text from the configuration or from requests to Java types. */
public final class ConversionService {

    private static final Pattern DURATION = Pattern.compile("(\\d+)\\s*(ns|us|ms|s|m|h|d)?");

    private static final Map<Class<?>, Function<String, Object>> CONVERTERS = Map.ofEntries(
            Map.entry(Integer.class, Integer::valueOf),
            Map.entry(Long.class, Long::valueOf),
            Map.entry(Short.class, Short::valueOf),
            Map.entry(Byte.class, Byte::valueOf),
            Map.entry(Double.class, Double::valueOf),
            Map.entry(Float.class, Float::valueOf),
            Map.entry(Boolean.class, ConversionService::toBoolean),
            Map.entry(Character.class, ConversionService::toCharacter),
            Map.entry(BigDecimal.class, BigDecimal::new),
            Map.entry(BigInteger.class, BigInteger::new),
            Map.entry(UUID.class, UUID::fromString),
            Map.entry(URI.class, URI::create),
            Map.entry(Path.class, Path::of),
            Map.entry(Charset.class, Charset::forName),
            Map.entry(InetAddress.class, ConversionService::toAddress),
            Map.entry(Duration.class, ConversionService::toDuration),
            Map.entry(DataSize.class, DataSize::parse),
            Map.entry(ZoneId.class, ZoneId::of),
            Map.entry(Instant.class, Instant::parse),
            Map.entry(LocalDate.class, LocalDate::parse),
            Map.entry(LocalTime.class, LocalTime::parse),
            Map.entry(LocalDateTime.class, LocalDateTime::parse),
            Map.entry(OffsetDateTime.class, OffsetDateTime::parse));

    private ConversionService() {}

    /** Tells whether text can be converted to the type itself, not only to a collection of it. */
    public static boolean isSimple(Class<?> type) {
        return type.isPrimitive() || type.isEnum() || type == String.class || type == Object.class
                || CONVERTERS.containsKey(type);
    }

    /** Tells whether text can be converted to the type. */
    public static boolean canConvert(Type type) {
        Class<?> raw = Types.raw(type);
        if (raw.isArray()) {
            return isSimple(raw.getComponentType());
        }
        if (isCollection(raw)) {
            return isSimple(Types.raw(Types.argument(type, Iterable.class, 0)));
        }
        return isSimple(raw) || raw == Optional.class && canConvert(Types.argument(type, Optional.class, 0));
    }

    private static boolean isCollection(Class<?> raw) {
        return raw == List.class || raw == Set.class || raw == java.util.Collection.class || raw == Iterable.class;
    }

    /**
     * Converts the text. Collections and arrays are separated by commas.
     *
     * @throws IllegalArgumentException if the text is not valid for the type
     */
    public static Object convert(String text, Type type) {
        Class<?> raw = Types.raw(type);
        if (raw.isArray() || isCollection(raw)) {
            var parts = new ArrayList<String>();
            if (!text.isBlank()) {
                for (String part : text.split(",", -1)) {
                    parts.add(part.strip());
                }
            }
            return convertAll(parts, type);
        }
        if (raw == Optional.class) {
            return Optional.of(convert(text, Types.argument(type, Optional.class, 0)));
        }
        return convertSimple(text, raw);
    }

    /** Converts each text to an element of the collection or array type. */
    public static Object convertAll(List<String> texts, Type type) {
        Class<?> raw = Types.raw(type);
        if (raw.isArray()) {
            Object array = Array.newInstance(raw.getComponentType(), texts.size());
            for (int i = 0; i < texts.size(); i++) {
                Array.set(array, i, convertSimple(texts.get(i), raw.getComponentType()));
            }
            return array;
        }
        if (!isCollection(raw)) {
            throw new IllegalArgumentException("Cannot convert text to " + type.getTypeName());
        }
        Class<?> elementType = Types.raw(Types.argument(type, Iterable.class, 0));
        var elements = raw == Set.class ? new LinkedHashSet<Object>() : new ArrayList<Object>();
        for (String text : texts) {
            elements.add(convertSimple(text, elementType));
        }
        return elements;
    }

    private static Object convertSimple(String text, Class<?> type) {
        if (type == String.class || type == Object.class) {
            return text;
        }
        Class<?> boxed = type.isPrimitive() ? java.lang.invoke.MethodType.methodType(type).wrap().returnType() : type;
        try {
            if (type.isEnum()) {
                return toEnum(text, type);
            }
            Function<String, Object> converter = CONVERTERS.get(boxed);
            if (converter != null) {
                return converter.apply(text.strip());
            }
        } catch (RuntimeException e) {
            // Different converters throw different exceptions
            throw new IllegalArgumentException("Not a valid " + type.getSimpleName(), e);
        }
        throw new IllegalArgumentException("Cannot convert text to " + type.getName());
    }

    private static Object toEnum(String text, Class<?> type) {
        String expected = canonical(text);
        for (Object constant : type.getEnumConstants()) {
            if (canonical(((Enum<?>) constant).name()).equals(expected)) {
                return constant;
            }
        }
        throw new IllegalArgumentException("Unknown constant");
    }

    private static String canonical(String name) {
        return name.strip().replace("-", "").replace("_", "").toLowerCase(Locale.ROOT);
    }

    private static Boolean toBoolean(String text) {
        return switch (text.toLowerCase(Locale.ROOT)) {
            case "true", "on", "yes", "1" -> true;
            case "false", "off", "no", "0" -> false;
            default -> throw new IllegalArgumentException("Not a boolean");
        };
    }

    private static Character toCharacter(String text) {
        if (text.length() != 1) {
            throw new IllegalArgumentException("Not a single character");
        }
        return text.charAt(0);
    }

    private static InetAddress toAddress(String text) {
        try {
            return InetAddress.getByName(text);
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("Unknown host", e);
        }
    }

    /** Accepts ISO-8601 and the short form such as 500ms. A plain number means milliseconds. */
    private static Duration toDuration(String text) {
        Matcher matcher = DURATION.matcher(text);
        if (!matcher.matches()) {
            return Duration.parse(text);
        }
        long amount = Long.parseLong(matcher.group(1));
        return switch (matcher.group(2)) {
            case "ns" -> Duration.ofNanos(amount);
            case "us" -> Duration.ofNanos(Math.multiplyExact(amount, 1000));
            case "s" -> Duration.ofSeconds(amount);
            case "m" -> Duration.ofMinutes(amount);
            case "h" -> Duration.ofHours(amount);
            case "d" -> Duration.ofDays(amount);
            case null, default -> Duration.ofMillis(amount);
        };
    }
}
