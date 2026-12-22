package dev.todaka.summarloom.mysql;

import dev.todaka.summarloom.core.Deadline;
import dev.todaka.summarloom.mysql.PacketReader.MalformedPacketException;
import dev.todaka.summarloom.sql.InvalidDataAccessApiUsageException;
import dev.todaka.summarloom.sql.ResultSet;
import dev.todaka.summarloom.sql.TypeMismatchDataAccessException;
import java.io.IOException;
import java.time.DateTimeException;
import java.util.List;

/** Reads rows from the connection while iterating. */
final class MySqlResultSet extends ResultSet {

    /** How many remaining rows to skip on closing. Beyond that, a new connection is cheaper. */
    private static final int MAX_SKIPPED_ROWS = 1000;

    private final MySqlConnection connection;
    private final List<Column> columns;
    private final boolean binary;
    private final Deadline deadline;
    /** The values of the current row, or null before the first and after the last one. */
    private byte[][] row;
    private boolean finished;

    MySqlResultSet(MySqlConnection connection, List<Column> columns, boolean binary, Deadline deadline) {
        this.connection = connection;
        this.columns = columns;
        this.binary = binary;
        this.deadline = deadline;
    }

    @Override
    public boolean next() {
        if (finished) {
            return false;
        }
        // Set first, because no more rows can be read after an exception
        finished = true;
        row = null;
        row = connection.readRow(this::parse, deadline);
        finished = row == null;
        return !finished;
    }

    private byte[][] parse(byte[] packet) throws MalformedPacketException {
        var in = new PacketReader(packet);
        var values = new byte[columns.size()][];
        if (binary) {
            in.skip(1);
            byte[] nulls = in.bytes((values.length + 9) / 8);
            for (int i = 0; i < values.length; i++) {
                // The first two bits are unused
                boolean isNull = (nulls[(i + 2) / 8] >>> (i + 2) % 8 & 1) != 0;
                values[i] = isNull ? null : columns.get(i).readBinary(in);
            }
        } else {
            for (int i = 0; i < values.length; i++) {
                if (in.isNullMarker()) {
                    in.skip(1);
                } else {
                    values[i] = in.prefixed();
                }
            }
        }
        if (in.remaining() > 0) {
            throw new MalformedPacketException("Unexpected data after a row");
        }
        return values;
    }

    @Override
    public int getColumnCount() {
        return columns.size();
    }

    @Override
    public String getColumnLabel(int column) {
        return columns.get(column - 1).label();
    }

    @Override
    protected Object value(int column) {
        if (row == null) {
            throw new InvalidDataAccessApiUsageException("There is no current row", null);
        }
        byte[] value = row[column - 1];
        try {
            return value == null ? null : columns.get(column - 1).decode(value, binary);
        } catch (DateTimeException | IllegalArgumentException | ArithmeticException | IOException e) {
            throw new TypeMismatchDataAccessException("Column '" + getColumnLabel(column)
                    + "' has a value without a counterpart in Java, such as the date 0000-00-00", e);
        }
    }

    @Override
    public void close() {
        for (int skipped = 0; !finished; skipped++) {
            if (skipped == MAX_SKIPPED_ROWS) {
                finished = true;
                connection.abandon();
            } else {
                next();
            }
        }
        row = null;
    }
}
