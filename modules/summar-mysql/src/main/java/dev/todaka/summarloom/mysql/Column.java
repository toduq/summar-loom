package dev.todaka.summarloom.mysql;

import dev.todaka.summarloom.mysql.PacketReader.MalformedPacketException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/** A column of a result. Knows how to read its values, which are encoded differently as text and as binary. */
record Column(String label, int type, int charset, int length, boolean unsigned) {

    static final int DECIMAL = 0;
    static final int TINY = 1;
    static final int SHORT = 2;
    static final int LONG = 3;
    static final int FLOAT = 4;
    static final int DOUBLE = 5;
    static final int NULL = 6;
    static final int TIMESTAMP = 7;
    static final int LONGLONG = 8;
    static final int INT24 = 9;
    static final int DATE = 10;
    static final int TIME = 11;
    static final int DATETIME = 12;
    static final int YEAR = 13;
    static final int BIT = 16;
    static final int VECTOR = 242;
    static final int JSON = 245;
    static final int NEWDECIMAL = 246;
    static final int BLOB = 252;
    static final int VAR_STRING = 253;
    static final int GEOMETRY = 255;

    private static final int BINARY_CHARSET = 63;
    private static final int UNSIGNED_FLAG = 32;

    static Column read(PacketReader in) throws MalformedPacketException {
        // Catalog, schema, table, original table
        for (int i = 0; i < 4; i++) {
            in.prefixed();
        }
        String label = in.prefixedText();
        in.prefixed();
        if (in.prefixedInteger() != 12) {
            throw new MalformedPacketException("Invalid column definition");
        }
        int charset = (int) in.integer(2);
        long length = in.integer(4);
        int type = (int) in.integer(1);
        int flags = (int) in.integer(2);
        return new Column(label, type, charset, (int) Math.min(length, Integer.MAX_VALUE), (flags & UNSIGNED_FLAG) != 0);
    }

    /** Reads the bytes of a value in the binary format. */
    byte[] readBinary(PacketReader in) throws MalformedPacketException {
        return switch (type) {
            case NULL -> new byte[0];
            case TINY -> in.bytes(1);
            case SHORT, YEAR -> in.bytes(2);
            case LONG, INT24, FLOAT -> in.bytes(4);
            case LONGLONG, DOUBLE -> in.bytes(8);
            case DATE, TIME, DATETIME, TIMESTAMP -> in.bytes((int) in.integer(1));
            default -> in.prefixed();
        };
    }

    /**
     * Converts a value.
     *
     * @throws java.time.DateTimeException if the value is a date such as 0000-00-00
     */
    Object decode(byte[] value, boolean binary) throws MalformedPacketException {
        return switch (type) {
            case NULL -> null;
            case TINY, SHORT, LONG, INT24, LONGLONG, YEAR -> binary
                    ? integer(new PacketReader(value).integer(value.length), value.length)
                    : integer(ascii(value));
            case FLOAT -> binary ? (Object) Float.intBitsToFloat((int) new PacketReader(value).integer(4))
                    : Float.valueOf(ascii(value));
            case DOUBLE -> binary ? (Object) Double.longBitsToDouble(new PacketReader(value).integer(8))
                    : Double.valueOf(ascii(value));
            case DECIMAL, NEWDECIMAL -> new BigDecimal(ascii(value));
            case DATE -> (binary ? binaryDateTime(value) : textDateTime(ascii(value))).toLocalDate();
            case DATETIME -> binary ? binaryDateTime(value) : textDateTime(ascii(value));
            // The time zone of the session is always UTC
            case TIMESTAMP -> (binary ? binaryDateTime(value) : textDateTime(ascii(value))).toInstant(ZoneOffset.UTC);
            case TIME -> binary ? binaryTime(value) : textTime(ascii(value));
            case BIT -> bits(value);
            case JSON -> new String(value, StandardCharsets.UTF_8);
            case VECTOR, GEOMETRY -> value;
            default -> charset == BINARY_CHARSET ? value : new String(value, StandardCharsets.UTF_8);
        };
    }

    private static String ascii(byte[] value) {
        return new String(value, StandardCharsets.US_ASCII);
    }

    private Object integer(long value, int bytes) {
        if (!unsigned) {
            int unused = 64 - 8 * bytes;
            value = value << unused >> unused;
        } else if (value < 0) {
            return new BigInteger(Long.toUnsignedString(value));
        }
        return narrow(value);
    }

    private Object integer(String text) {
        return type == LONGLONG && unsigned ? new BigInteger(text) : narrow(Long.parseLong(text));
    }

    /** Selects the smallest type that has room for all values of the column. */
    private Object narrow(long value) {
        if (type == LONGLONG) {
            return unsigned ? BigInteger.valueOf(value) : (Object) value;
        }
        return type == LONG && unsigned ? (Object) value : (Object) (int) value;
    }

    /** BIT(1) is a boolean; longer ones are numbers. */
    private Object bits(byte[] value) {
        var number = new BigInteger(1, value);
        return length == 1 ? (Object) (number.signum() != 0) : length < 64 ? (Object) number.longValue() : number;
    }

    private static LocalDateTime binaryDateTime(byte[] value) throws MalformedPacketException {
        var in = new PacketReader(value);
        // Zeros at the end are left out
        return LocalDateTime.of((int) optional(in, 2), (int) optional(in, 1), (int) optional(in, 1),
                (int) optional(in, 1), (int) optional(in, 1), (int) optional(in, 1), (int) optional(in, 4) * 1000);
    }

    private static Duration binaryTime(byte[] value) throws MalformedPacketException {
        var in = new PacketReader(value);
        boolean negative = optional(in, 1) != 0;
        var duration = Duration.ofDays(optional(in, 4)).plusHours(optional(in, 1)).plusMinutes(optional(in, 1))
                .plusSeconds(optional(in, 1)).plusNanos(optional(in, 4) * 1000);
        return negative ? duration.negated() : duration;
    }

    private static long optional(PacketReader in, int length) throws MalformedPacketException {
        return in.remaining() == 0 ? 0 : in.integer(length);
    }

    private static LocalDateTime textDateTime(String text) {
        return text.length() == 10 ? LocalDate.parse(text).atStartOfDay() : LocalDateTime.parse(text.replace(' ', 'T'));
    }

    private static Duration textTime(String text) {
        boolean negative = text.startsWith("-");
        String[] parts = (negative ? text.substring(1) : text).split(":");
        var seconds = new BigDecimal(parts[2]);
        var duration = Duration.ofHours(Long.parseLong(parts[0])).plusMinutes(Long.parseLong(parts[1]))
                .plusNanos(seconds.movePointRight(9).longValueExact());
        return negative ? duration.negated() : duration;
    }
}
