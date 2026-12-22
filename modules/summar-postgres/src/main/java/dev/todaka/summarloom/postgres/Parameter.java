package dev.todaka.summarloom.postgres;

import dev.todaka.summarloom.postgres.Column.Type;
import dev.todaka.summarloom.sql.InvalidDataAccessApiUsageException;
import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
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
import java.util.UUID;

/**
 * The encoding of one parameter.
 *
 * @param oid the type, or 0 to let the server derive it from the statement. This is the case for
 *         strings, which can therefore stand for values of any type, such as jsonb or an enumeration
 */
record Parameter(int oid, boolean binary, byte[] value) {

    private static final Parameter NULL = new Parameter(0, false, null);

    /** @throws InvalidDataAccessApiUsageException if there is no encoding for the type */
    static Parameter of(Object value) {
        try {
            return switch (value) {
                case null -> NULL;
                case byte[] bytes -> new Parameter(Type.BYTEA.oid, true, bytes);
                case Object array when array.getClass().isArray() -> array(array);
                default -> scalar(value);
            };
        } catch (ArithmeticException | DateTimeException e) {
            throw new InvalidDataAccessApiUsageException("PostgreSQL cannot represent the " + value.getClass().getSimpleName()
                    + " value", e);
        }
    }

    private static Parameter scalar(Object value) {
        return switch (value) {
            case String text -> text(0, text);
            case Integer number -> binary(Type.INT4, number, 4);
            case Long number -> binary(Type.INT8, number, 8);
            case Short number -> binary(Type.INT2, number, 2);
            case Byte number -> binary(Type.INT2, number, 2);
            case Boolean flag -> binary(Type.BOOL, flag ? 1 : 0, 1);
            case Float number -> binary(Type.FLOAT4, Float.floatToIntBits(number), 4);
            case Double number -> binary(Type.FLOAT8, Double.doubleToLongBits(number), 8);
            case BigDecimal number -> text(Type.NUMERIC.oid, number.toString());
            case BigInteger number -> text(Type.NUMERIC.oid, number.toString());
            case CharSequence text -> text(0, text.toString());
            case Character character -> text(0, character.toString());
            case Enum<?> constant -> text(0, constant.name());
            case UUID uuid -> new Parameter(Type.UUID.oid, true, new MessageWriter()
                    .bytes(bytes(uuid.getMostSignificantBits(), 8)).bytes(bytes(uuid.getLeastSignificantBits(), 8))
                    .toByteArray());
            case LocalDate date -> binary(Type.DATE,
                    Math.toIntExact(date.toEpochDay() - Column.EPOCH.toEpochDay()), 4);
            case LocalDateTime dateTime -> binary(Type.TIMESTAMP, micros(dateTime.toInstant(ZoneOffset.UTC)), 8);
            case Instant instant -> binary(Type.TIMESTAMPTZ, micros(instant), 8);
            case OffsetDateTime dateTime -> binary(Type.TIMESTAMPTZ, micros(dateTime.toInstant()), 8);
            case ZonedDateTime dateTime -> binary(Type.TIMESTAMPTZ, micros(dateTime.toInstant()), 8);
            case LocalTime time -> binary(Type.TIME, time.toNanoOfDay() / 1000, 8);
            case Duration duration -> new Parameter(Type.INTERVAL.oid, true, new MessageWriter()
                    .bytes(bytes(Math.addExact(Math.multiplyExact(duration.getSeconds(), Column.MICROS),
                            duration.getNano() / 1000), 8))
                    .integer(0, 4).integer(0, 4).toByteArray());
            case Year year -> scalar(year.getValue());
            default -> throw new InvalidDataAccessApiUsageException("Unsupported parameter type "
                    + value.getClass().getName(), null);
        };
    }

    /** Fractions of microseconds are cut off, so that a time never moves into the future. */
    private static long micros(Instant instant) {
        long micros = Math.addExact(Math.multiplyExact(instant.getEpochSecond() - Column.EPOCH_SECOND, Column.MICROS),
                instant.getNano() / 1000);
        if (micros == Long.MAX_VALUE || micros == Long.MIN_VALUE) {
            throw new ArithmeticException("Infinity");
        }
        return micros;
    }

    private static Parameter text(int oid, String text) {
        return new Parameter(oid, false, text.getBytes(StandardCharsets.UTF_8));
    }

    private static Parameter binary(Type type, long value, int length) {
        return new Parameter(type.oid, true, bytes(value, length));
    }

    private static byte[] bytes(long value, int length) {
        var bytes = new byte[length];
        for (int i = 0; i < length; i++) {
            bytes[i] = (byte) (value >>> 8 * (length - 1 - i));
        }
        return bytes;
    }

    private static Parameter array(Object array) {
        Class<?> component = array.getClass().getComponentType();
        int length = Array.getLength(array);
        Type type = elementType(component);
        if (type == null) {
            throw new InvalidDataAccessApiUsageException("Unsupported parameter type "
                    + array.getClass().getSimpleName(), null);
        }
        if (type == Type.NUMERIC) {
            var text = new StringBuilder("{");
            for (int i = 0; i < length; i++) {
                text.append(i == 0 ? "" : ",").append(Array.get(array, i));
            }
            return text(type.arrayOid, text.append('}').toString());
        }
        var out = new MessageWriter().integer(length == 0 ? 0 : 1, 4).integer(1, 4).integer(type.oid, 4);
        if (length > 0) {
            out.integer(length, 4).integer(1, 4);
        }
        for (int i = 0; i < length; i++) {
            Object element = Array.get(array, i);
            byte[] value = element == null ? null
                    : element instanceof byte[] bytes ? bytes : scalar(element).value;
            out.integer(value == null ? -1 : value.length, 4);
            if (value != null) {
                out.bytes(value);
            }
        }
        return new Parameter(type.arrayOid, true, out.toByteArray());
    }

    private static Type elementType(Class<?> type) {
        if (type == String.class || type.isEnum()) {
            return Type.TEXT;
        } else if (type == Integer.class || type == int.class) {
            return Type.INT4;
        } else if (type == Long.class || type == long.class) {
            return Type.INT8;
        } else if (type == Short.class || type == short.class) {
            return Type.INT2;
        } else if (type == Boolean.class || type == boolean.class) {
            return Type.BOOL;
        } else if (type == Float.class || type == float.class) {
            return Type.FLOAT4;
        } else if (type == Double.class || type == double.class) {
            return Type.FLOAT8;
        } else if (type == BigDecimal.class || type == BigInteger.class) {
            return Type.NUMERIC;
        } else if (type == UUID.class) {
            return Type.UUID;
        } else if (type == LocalDate.class) {
            return Type.DATE;
        } else if (type == LocalTime.class) {
            return Type.TIME;
        } else if (type == LocalDateTime.class) {
            return Type.TIMESTAMP;
        } else if (type == Instant.class || type == OffsetDateTime.class || type == ZonedDateTime.class) {
            return Type.TIMESTAMPTZ;
        } else if (type == Duration.class) {
            return Type.INTERVAL;
        } else if (type == byte[].class) {
            return Type.BYTEA;
        }
        return null;
    }
}
