package dev.todaka.summarloom.sql;

import java.math.BigDecimal;

/**
 * The rows returned by a query, positioned before the first one. Columns are found by their label,
 * ignoring case, or by their number starting with 1.
 */
public abstract class ResultSet implements AutoCloseable {

    private boolean wasNull;

    /** Moves to the next row. Returns false after the last one. */
    public abstract boolean next();

    public abstract int getColumnCount();

    public abstract String getColumnLabel(int column);

    /** Returns the value in the type that fits the column best, or null. */
    protected abstract Object value(int column);

    @Override
    public abstract void close();

    /** Whether the value read last was NULL. The methods for primitive types return 0 or false for it. */
    public boolean wasNull() {
        return wasNull;
    }

    /**
     * Returns the number of the first column with the label.
     *
     * @throws InvalidDataAccessApiUsageException if there is none
     */
    public int findColumn(String label) {
        for (int column = 1; column <= getColumnCount(); column++) {
            if (getColumnLabel(column).equalsIgnoreCase(label)) {
                return column;
            }
        }
        throw new InvalidDataAccessApiUsageException("The result has no column '" + label + "'", null);
    }

    public Object getObject(int column) {
        if (column < 1 || column > getColumnCount()) {
            throw new InvalidDataAccessApiUsageException("The result has no column " + column, null);
        }
        Object value = value(column);
        wasNull = value == null;
        return value;
    }

    /**
     * Returns the value converted to the type.
     *
     * @throws TypeMismatchDataAccessException if this would lose information
     */
    public <T> T getObject(int column, Class<T> type) {
        Object value = getObject(column);
        try {
            return SqlValues.convert(value, type);
        } catch (TypeMismatchDataAccessException e) {
            throw new TypeMismatchDataAccessException("Column '" + getColumnLabel(column) + "': " + e.getMessage(), e);
        }
    }

    public Object getObject(String label) {
        return getObject(findColumn(label));
    }

    public <T> T getObject(String label, Class<T> type) {
        return getObject(findColumn(label), type);
    }

    public String getString(int column) {
        return getObject(column, String.class);
    }

    public String getString(String label) {
        return getString(findColumn(label));
    }

    public boolean getBoolean(int column) {
        Boolean value = getObject(column, Boolean.class);
        return value == null ? false : value;
    }

    public boolean getBoolean(String label) {
        return getBoolean(findColumn(label));
    }

    public int getInt(int column) {
        Integer value = getObject(column, Integer.class);
        return value == null ? 0 : value;
    }

    public int getInt(String label) {
        return getInt(findColumn(label));
    }

    public long getLong(int column) {
        Long value = getObject(column, Long.class);
        return value == null ? 0 : value;
    }

    public long getLong(String label) {
        return getLong(findColumn(label));
    }

    public double getDouble(int column) {
        Double value = getObject(column, Double.class);
        return value == null ? 0 : value;
    }

    public double getDouble(String label) {
        return getDouble(findColumn(label));
    }

    public BigDecimal getBigDecimal(int column) {
        return getObject(column, BigDecimal.class);
    }

    public BigDecimal getBigDecimal(String label) {
        return getBigDecimal(findColumn(label));
    }

    public byte[] getBytes(int column) {
        return getObject(column, byte[].class);
    }

    public byte[] getBytes(String label) {
        return getBytes(findColumn(label));
    }
}
