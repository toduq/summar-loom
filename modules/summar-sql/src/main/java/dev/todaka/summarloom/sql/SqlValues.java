package dev.todaka.summarloom.sql;

import java.lang.invoke.MethodType;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.Year;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.Temporal;
import java.util.Optional;
import java.util.UUID;

/** Converts values from databases to the types that applications use, never losing information. */
final class SqlValues {

    private SqlValues() {}

    /** Tells whether a single column can be converted to the type. */
    static boolean isSimple(Class<?> type) {
        return type.isPrimitive() || type.isEnum() || type == Object.class || type == String.class
                || type == byte[].class || type == Boolean.class || type == Character.class || type == UUID.class
                || Number.class.isAssignableFrom(type) || Temporal.class.isAssignableFrom(type)
                || type == Duration.class || type.isArray();
    }

    /** Prepares a parameter for the driver. */
    static Object toParameter(Object value) {
        return switch (value) {
            case Optional<?> optional -> toParameter(optional.orElse(null));
            case Enum<?> constant -> constant.name();
            case null, default -> value;
        };
    }

    /** Returns null for null, even if the type is primitive. */
    @SuppressWarnings("unchecked") // The result is null or of the wrapper type
    static <T> T convert(Object value, Class<T> type) {
        Class<?> target = MethodType.methodType(type).wrap().returnType();
        if (value == null || target.isInstance(value)) {
            return (T) value;
        }
        Object converted;
        try {
            converted = tryConvert(value, target);
        } catch (ArithmeticException | IllegalArgumentException | DateTimeException e) {
            throw mismatch(value, type, e);
        }
        if (converted == null) {
            throw mismatch(value, type, null);
        }
        return (T) converted;
    }

    private static TypeMismatchDataAccessException mismatch(Object value, Class<?> type, Throwable cause) {
        // Without the value itself, which could be confidential
        return new TypeMismatchDataAccessException("Cannot convert the value of type "
                + value.getClass().getSimpleName() + " to " + type.getSimpleName(), cause);
    }

    /** Returns null if there is no conversion. */
    private static Object tryConvert(Object value, Class<?> type) {
        if (type == String.class) {
            return value instanceof byte[] ? null
                    : value instanceof BigDecimal decimal ? decimal.toPlainString() : value.toString();
        } else if (type.isEnum()) {
            return value instanceof String name ? toEnum(name, type) : null;
        } else if (type == Boolean.class) {
            return value instanceof Number number ? toDecimal(number).signum() != 0
                    : value instanceof String text ? toBoolean(text) : null;
        } else if (Number.class.isAssignableFrom(type)) {
            return switch (value) {
                case Number number -> toNumber(number, type);
                case Boolean flag -> toNumber(flag ? 1 : 0, type);
                case String text -> toNumber(new BigDecimal(text.strip()), type);
                default -> null;
            };
        } else if (type == Character.class) {
            return value instanceof String text && text.length() == 1 ? text.charAt(0) : null;
        } else if (type == UUID.class) {
            return switch (value) {
                case String text -> UUID.fromString(text);
                case byte[] bytes when bytes.length == 16 -> {
                    var buffer = ByteBuffer.wrap(bytes);
                    yield new UUID(buffer.getLong(), buffer.getLong());
                }
                default -> null;
            };
        } else if (type == byte[].class) {
            return value instanceof String text ? text.getBytes(StandardCharsets.UTF_8) : null;
        } else if (type == LocalTime.class && value instanceof Duration duration) {
            return duration.isNegative() || duration.compareTo(Duration.ofDays(1)) >= 0
                    ? null : LocalTime.ofNanoOfDay(duration.toNanos());
        } else if (type == Year.class && value instanceof Integer year) {
            return Year.of(year);
        }
        // Timestamps without a time zone are taken to be in UTC, which is also how they are written
        LocalDateTime dateTime = switch (value) {
            case LocalDateTime local -> local;
            case LocalDate date -> date.atStartOfDay();
            case Instant instant -> LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
            case OffsetDateTime offset -> offset.withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
            default -> null;
        };
        if (dateTime == null) {
            return null;
        } else if (type == LocalDateTime.class) {
            return dateTime;
        } else if (type == Instant.class) {
            return dateTime.toInstant(ZoneOffset.UTC);
        } else if (type == OffsetDateTime.class) {
            return dateTime.atOffset(ZoneOffset.UTC);
        } else if (type == ZonedDateTime.class) {
            return dateTime.atZone(ZoneOffset.UTC);
        } else if (type == LocalDate.class) {
            return dateTime.toLocalTime().equals(LocalTime.MIDNIGHT) ? dateTime.toLocalDate() : null;
        }
        return null;
    }

    private static Object toNumber(Number number, Class<?> type) {
        if (type == Double.class) {
            return number.doubleValue();
        } else if (type == Float.class) {
            // A FLOAT column may be read as a double, whose value has no exact counterpart in decimal
            float value = number.floatValue();
            return number instanceof Double exact && value != exact && !exact.isNaN() ? null : (Object) value;
        }
        BigDecimal decimal = toDecimal(number);
        if (type == BigDecimal.class) {
            return decimal;
        } else if (type == BigInteger.class) {
            return decimal.toBigIntegerExact();
        } else if (type == Long.class) {
            return decimal.longValueExact();
        } else if (type == Integer.class) {
            return decimal.intValueExact();
        } else if (type == Short.class) {
            return decimal.shortValueExact();
        } else if (type == Byte.class) {
            return decimal.byteValueExact();
        } else if (type == Number.class) {
            return number;
        }
        return null;
    }

    private static BigDecimal toDecimal(Number number) {
        return switch (number) {
            case BigDecimal decimal -> decimal;
            case BigInteger integer -> new BigDecimal(integer);
            case Double _, Float _ -> new BigDecimal(number.toString());
            default -> BigDecimal.valueOf(number.longValue());
        };
    }

    private static Object toEnum(String name, Class<?> type) {
        for (Object constant : type.getEnumConstants()) {
            if (((Enum<?>) constant).name().equals(name)) {
                return constant;
            }
        }
        return null;
    }

    private static Boolean toBoolean(String text) {
        return switch (text.toLowerCase(java.util.Locale.ROOT)) {
            case "true", "t", "yes", "y", "1" -> true;
            case "false", "f", "no", "n", "0" -> false;
            default -> null;
        };
    }
}
