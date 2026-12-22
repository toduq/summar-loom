package dev.todaka.summarloom.sql;

/** Converts one row of a result to an object. */
@FunctionalInterface
public interface RowMapper<T> {

    /** @param rowNumber the number of the row, starting with 0 */
    T mapRow(ResultSet resultSet, int rowNumber);
}
