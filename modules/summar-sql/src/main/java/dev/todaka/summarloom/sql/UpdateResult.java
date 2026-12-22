package dev.todaka.summarloom.sql;

/**
 * The outcome of a statement that returns no rows.
 *
 * @param updateCount the number of rows that were matched, inserted, or deleted
 * @param generatedKey the key generated for the first inserted row, or null
 */
public record UpdateResult(long updateCount, Number generatedKey) {
}
