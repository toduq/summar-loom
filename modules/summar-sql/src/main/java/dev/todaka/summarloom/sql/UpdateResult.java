package dev.todaka.summarloom.sql;

import java.util.List;
import java.util.Map;

/**
 * The outcome of a statement that returns no rows.
 *
 * @param updateCount the number of rows that were matched, inserted, or deleted
 * @param generatedKeys the generated values by column name for each row, if they were requested
 */
public record UpdateResult(long updateCount, List<Map<String, Object>> generatedKeys) {
}
