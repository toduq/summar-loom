package dev.todaka.summarloom.sql;

import java.util.List;
import java.util.Map;

/**
 * Receives the values that the database generated for inserted rows.
 *
 * <p>MySQL reports only the number generated for the first row. PostgreSQL reports the columns that
 * the caller names, or else all of them.
 */
public final class KeyHolder {

    private List<Map<String, Object>> keys = List.of();

    /**
     * Returns the only key of the only row, or null if none was generated.
     *
     * @throws InvalidDataAccessApiUsageException if there are several values, or if it is not a number
     */
    public Number getKey() {
        return switch (single()) {
            case null -> null;
            case Number number -> number;
            default -> throw new InvalidDataAccessApiUsageException("The key is not a number. Use getKeyAs()", null);
        };
    }

    /** Like {@link #getKey()}, but converted to the type, for example a UUID. */
    public <T> T getKeyAs(Class<T> type) {
        return SqlValues.convert(single(), type);
    }

    /** Returns the generated values of the only row by column name, or null if there are none. */
    public Map<String, Object> getKeys() {
        if (keys.size() > 1) {
            throw new InvalidDataAccessApiUsageException("Keys were generated for several rows. Use getKeyList()", null);
        }
        return keys.isEmpty() ? null : keys.getFirst();
    }

    public List<Map<String, Object>> getKeyList() {
        return keys;
    }

    private Object single() {
        Map<String, Object> row = getKeys();
        if (row == null || row.isEmpty()) {
            return null;
        }
        if (row.size() > 1) {
            throw new InvalidDataAccessApiUsageException("The database returned the columns " + row.keySet()
                    + ". Name the key column in update(), or use getKeys()", null);
        }
        return row.values().iterator().next();
    }

    void setKeys(List<Map<String, Object>> keys) {
        this.keys = keys;
    }
}
