package dev.todaka.summarloom.sql;

/** Receives the key that the database generated for an inserted row. */
public final class KeyHolder {

    private Number key;

    /** Returns the key, or null if none was generated. If several rows were inserted, it belongs to the first. */
    public Number getKey() {
        return key;
    }

    /** Returns the key converted to the type, or null if none was generated. */
    public <T> T getKeyAs(Class<T> type) {
        return SqlValues.convert(key, type);
    }

    void setKey(Number key) {
        this.key = key;
    }
}
