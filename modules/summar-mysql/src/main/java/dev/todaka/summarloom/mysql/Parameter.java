package dev.todaka.summarloom.mysql;

import dev.todaka.summarloom.sql.InvalidDataAccessApiUsageException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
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

/** The encoding of one parameter of a prepared statement. */
record Parameter(int type, byte[] value) {

    private static final Duration MAX_TIME = Duration.ofHours(838).plusMinutes(59).plusSeconds(59);

    private static final Parameter NULL = new Parameter(Column.NULL, null);

    /** @throws InvalidDataAccessApiUsageException if there is no encoding for the type */
    static Parameter of(Object value) {
        return switch (value) {
            case null -> NULL;
            case String text -> text(text);
            case Integer number -> new Parameter(Column.LONG, new PacketWriter().integer(number, 4).toByteArray());
            case Long number -> new Parameter(Column.LONGLONG, new PacketWriter().integer(number, 8).toByteArray());
            case Short number -> of(number.intValue());
            case Byte number -> of(number.intValue());
            case Boolean flag -> new Parameter(Column.TINY, new byte[] {(byte) (flag ? 1 : 0)});
            case Float number -> new Parameter(Column.FLOAT,
                    new PacketWriter().integer(Float.floatToIntBits(finite(number)), 4).toByteArray());
            case Double number -> new Parameter(Column.DOUBLE,
                    new PacketWriter().integer(Double.doubleToLongBits(finite(number)), 8).toByteArray());
            case BigDecimal number -> decimal(number.toPlainString());
            case BigInteger number -> decimal(number.toString());
            case byte[] bytes -> new Parameter(Column.BLOB, new PacketWriter().prefixed(bytes).toByteArray());
            case CharSequence text -> text(text.toString());
            case Character character -> text(character.toString());
            case UUID uuid -> text(uuid.toString());
            case LocalDate date -> new Parameter(Column.DATE, date(new PacketWriter().integer(4, 1), date).toByteArray());
            case LocalDateTime dateTime -> dateTime(dateTime);
            case Instant instant -> dateTime(LocalDateTime.ofInstant(instant, ZoneOffset.UTC));
            case OffsetDateTime dateTime -> of(dateTime.toInstant());
            case ZonedDateTime dateTime -> of(dateTime.toInstant());
            case LocalTime time -> time(Duration.ofNanos(time.toNanoOfDay()));
            case Duration duration -> time(duration);
            case Year year -> of(year.getValue());
            default -> throw new InvalidDataAccessApiUsageException("Unsupported parameter type "
                    + value.getClass().getName(), null);
        };
    }

    private static <T extends Number> T finite(T number) {
        if (!Double.isFinite(number.doubleValue())) {
            throw new InvalidDataAccessApiUsageException("MySQL cannot store " + number, null);
        }
        return number;
    }

    private static Parameter text(String text) {
        return new Parameter(Column.VAR_STRING,
                new PacketWriter().prefixed(text.getBytes(StandardCharsets.UTF_8)).toByteArray());
    }

    private static Parameter decimal(String number) {
        return new Parameter(Column.NEWDECIMAL,
                new PacketWriter().prefixed(number.getBytes(StandardCharsets.US_ASCII)).toByteArray());
    }

    private static PacketWriter date(PacketWriter out, LocalDate date) {
        if (date.getYear() < 0 || date.getYear() > 9999) {
            throw new InvalidDataAccessApiUsageException("MySQL cannot store the year " + date.getYear(), null);
        }
        return out.integer(date.getYear(), 2).integer(date.getMonthValue(), 1).integer(date.getDayOfMonth(), 1);
    }

    private static Parameter dateTime(LocalDateTime value) {
        return new Parameter(Column.DATETIME, date(new PacketWriter().integer(11, 1), value.toLocalDate())
                .integer(value.getHour(), 1).integer(value.getMinute(), 1).integer(value.getSecond(), 1)
                .integer(value.getNano() / 1000, 4).toByteArray());
    }

    private static Parameter time(Duration value) {
        Duration absolute = value.abs();
        if (absolute.compareTo(MAX_TIME) > 0) {
            // MySQL 8.4 would silently store the maximum instead
            throw new InvalidDataAccessApiUsageException("MySQL cannot store the time " + value, null);
        }
        return new Parameter(Column.TIME, new PacketWriter().integer(12, 1).integer(value.isNegative() ? 1 : 0, 1)
                .integer(absolute.toDays(), 4).integer(absolute.toHoursPart(), 1).integer(absolute.toMinutesPart(), 1)
                .integer(absolute.toSecondsPart(), 1).integer(absolute.toNanosPart() / 1000, 4).toByteArray());
    }
}
