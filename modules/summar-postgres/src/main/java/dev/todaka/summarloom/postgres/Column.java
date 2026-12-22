package dev.todaka.summarloom.postgres;

import dev.todaka.summarloom.sql.TypeMismatchDataAccessException;
import java.io.IOException;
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
import java.time.OffsetTime;
import java.time.ZoneOffset;
import java.util.UUID;

/** A column of a result, and the conversion of its values. */
record Column(String label, int oid) {

    /** The types whose binary format is known, with the types of their arrays. All others are read as text. */
    enum Type {
        BOOL(16, 1000, Boolean.class),
        BYTEA(17, 1001, byte[].class),
        NAME(19, 1003, String.class),
        INT8(20, 1016, Long.class),
        INT2(21, 1005, Integer.class),
        INT4(23, 1007, Integer.class),
        TEXT(25, 1009, String.class),
        OID(26, 1028, Long.class),
        JSON(114, 199, String.class),
        XML(142, 143, String.class),
        FLOAT4(700, 1021, Float.class),
        FLOAT8(701, 1022, Double.class),
        UNKNOWN(705, -1, String.class),
        BPCHAR(1042, 1014, String.class),
        VARCHAR(1043, 1015, String.class),
        DATE(1082, 1182, LocalDate.class),
        TIME(1083, 1183, LocalTime.class),
        TIMESTAMP(1114, 1115, LocalDateTime.class),
        TIMESTAMPTZ(1184, 1185, Instant.class),
        INTERVAL(1186, 1187, Duration.class),
        TIMETZ(1266, 1270, OffsetTime.class),
        NUMERIC(1700, 1231, BigDecimal.class),
        UUID(2950, 2951, UUID.class),
        JSONB(3802, 3807, String.class);

        final int oid;
        final int arrayOid;
        final Class<?> javaType;

        Type(int oid, int arrayOid, Class<?> javaType) {
            this.oid = oid;
            this.arrayOid = arrayOid;
            this.javaType = javaType;
        }

        private static final Type[] VALUES = values();

        static Type ofOid(int oid) {
            for (Type type : VALUES) {
                if (type.oid == oid) {
                    return type;
                }
            }
            return null;
        }

        static Type ofArray(int oid) {
            for (Type type : VALUES) {
                if (type.arrayOid == oid) {
                    return type;
                }
            }
            return null;
        }
    }

    static final LocalDate EPOCH = LocalDate.of(2000, 1, 1);
    /** The start of 2000-01-01, the origin of timestamps, in seconds since 1970. */
    static final long EPOCH_SECOND = EPOCH.toEpochSecond(LocalTime.MIDNIGHT, ZoneOffset.UTC);

    static final long MICROS = 1_000_000;

    boolean isBinary() {
        return Type.ofOid(oid) != null || oid > 0 && Type.ofArray(oid) != null;
    }

    Object decode(byte[] value) {
        try {
            var in = new MessageReader(value);
            Type type = Type.ofOid(oid);
            Object result = type != null ? decode(type, in) : isBinary() ? decodeArray(in) : in.rest();
            if (in.remaining() > 0) {
                throw new MalformedMessageException("Unexpected data after a value");
            }
            return result;
        } catch (DateTimeException | ArithmeticException | IOException e) {
            throw new TypeMismatchDataAccessException("Column '" + label
                    + "' has a value without a counterpart in Java, such as the date infinity", e);
        }
    }

    private static Object decode(Type type, MessageReader in) throws MalformedMessageException {
        return switch (type) {
            case BOOL -> in.uint8() != 0;
            case BYTEA -> in.bytes(in.remaining());
            case NAME, TEXT, JSON, XML, UNKNOWN, BPCHAR, VARCHAR -> in.rest();
            case JSONB -> {
                if (in.uint8() != 1) {
                    throw new MalformedMessageException("Unknown version of jsonb");
                }
                yield in.rest();
            }
            case INT2 -> in.int16();
            case INT4 -> in.int32();
            case INT8 -> in.int64();
            case OID -> in.int32() & 0xffffffffL;
            case FLOAT4 -> Float.intBitsToFloat(in.int32());
            case FLOAT8 -> Double.longBitsToDouble(in.int64());
            case NUMERIC -> decodeNumeric(in);
            case UUID -> new UUID(in.int64(), in.int64());
            case DATE -> {
                int days = in.int32();
                if (days == Integer.MAX_VALUE || days == Integer.MIN_VALUE) {
                    throw new DateTimeException("Infinite date");
                }
                yield EPOCH.plusDays(days);
            }
            case TIME -> LocalTime.ofNanoOfDay(Math.multiplyExact(in.int64(), 1000L));
            case TIMETZ -> LocalTime.ofNanoOfDay(Math.multiplyExact(in.int64(), 1000L))
                    .atOffset(ZoneOffset.ofTotalSeconds(Math.negateExact(in.int32())));
            case TIMESTAMP -> LocalDateTime.ofInstant(decodeTimestamp(in), ZoneOffset.UTC);
            case TIMESTAMPTZ -> decodeTimestamp(in);
            case INTERVAL -> {
                long micros = in.int64();
                int days = in.int32();
                if (in.int32() != 0) {
                    throw new DateTimeException("Months have no fixed duration");
                }
                // A day always has 24 hours, because the time zone of the session is UTC
                yield Duration.of(micros, java.time.temporal.ChronoUnit.MICROS).plusDays(days);
            }
        };
    }

    private static Instant decodeTimestamp(MessageReader in) throws MalformedMessageException {
        long micros = in.int64();
        if (micros == Long.MAX_VALUE || micros == Long.MIN_VALUE) {
            throw new DateTimeException("Infinite timestamp");
        }
        return Instant.ofEpochSecond(EPOCH_SECOND + Math.floorDiv(micros, MICROS), Math.floorMod(micros, MICROS) * 1000);
    }

    /** Reads digits with the base 10000. */
    private static BigDecimal decodeNumeric(MessageReader in) throws MalformedMessageException {
        int count = in.uint16();
        int weight = in.int16();
        int sign = in.uint16();
        int scale = in.uint16();
        if (sign != 0 && sign != 0x4000) {
            throw new ArithmeticException("NaN or infinity");
        }
        if (in.remaining() != count * 2L) {
            throw new MalformedMessageException("Invalid numeric value");
        }
        var digits = new StringBuilder(count * 4 + 1).append('0');
        for (int i = 0; i < count; i++) {
            int digit = in.uint16();
            if (digit > 9999) {
                throw new MalformedMessageException("Invalid numeric value");
            }
            digits.append(Integer.toString(10_000 + digit), 1, 5);
        }
        var unscaled = new BigInteger(digits.toString());
        // The first digit has the value digit * 10000^weight. No digits are lost by setting the scale
        var value = new BigDecimal(unscaled, 4 * (count - 1 - weight)).setScale(scale);
        return sign == 0 ? value : value.negate();
    }

    private static Object decodeArray(MessageReader in) throws MalformedMessageException {
        int dimensions = in.int32();
        in.int32();
        Type type = Type.ofOid(in.int32());
        if (type == null) {
            throw new MalformedMessageException("Unexpected type in an array");
        }
        if (dimensions == 0) {
            return Array.newInstance(type.javaType, 0);
        } else if (dimensions != 1) {
            throw new ArithmeticException("Arrays with several dimensions are not supported");
        }
        int length = in.int32();
        in.int32();
        // Every element needs at least the four bytes of its length
        if (length < 0 || length > in.remaining() / 4) {
            throw new MalformedMessageException("Invalid length of an array");
        }
        Object array = Array.newInstance(type.javaType, length);
        for (int i = 0; i < length; i++) {
            byte[] element = in.value();
            if (element != null) {
                var elementIn = new MessageReader(element);
                Array.set(array, i, decode(type, elementIn));
                if (elementIn.remaining() > 0) {
                    throw new MalformedMessageException("Unexpected data after a value");
                }
            }
        }
        return array;
    }
}
