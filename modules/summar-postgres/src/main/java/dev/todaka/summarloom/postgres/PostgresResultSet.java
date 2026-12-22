package dev.todaka.summarloom.postgres;

import dev.todaka.summarloom.core.Deadline;
import dev.todaka.summarloom.sql.InvalidDataAccessApiUsageException;
import dev.todaka.summarloom.sql.ResultSet;
import java.util.List;

/** Reads rows from the connection while iterating. */
final class PostgresResultSet extends ResultSet {

    /** How many remaining rows to skip on closing. Beyond that, a new connection is cheaper. */
    private static final int MAX_SKIPPED_ROWS = 1000;

    private final PostgresConnection connection;
    private final List<Column> columns;
    private final Deadline deadline;
    /** The values of the current row, or null before the first and after the last one. */
    private byte[][] row;
    private boolean finished;

    PostgresResultSet(PostgresConnection connection, List<Column> columns, Deadline deadline) {
        this.connection = connection;
        this.columns = columns;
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
        row = connection.readRow(columns.size(), deadline);
        finished = row == null;
        return !finished;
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
        return value == null ? null : columns.get(column - 1).decode(value);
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
