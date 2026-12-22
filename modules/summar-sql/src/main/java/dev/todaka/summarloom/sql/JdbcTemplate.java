package dev.todaka.summarloom.sql;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/**
 * Runs SQL statements with question marks as parameters. Takes part in the transaction of the
 * current thread. Named like its counterpart in Spring, although it does not use JDBC.
 */
public final class JdbcTemplate {

    private final DataSource dataSource;
    private final Duration queryTimeout;

    public JdbcTemplate(DataSource dataSource) {
        this(dataSource, null);
    }

    /** @param queryTimeout the time limit for each statement, or null */
    public JdbcTemplate(DataSource dataSource, Duration queryTimeout) {
        this.dataSource = dataSource;
        this.queryTimeout = queryTimeout;
    }

    DataSource dataSource() {
        return dataSource;
    }

    /** Runs a statement without parameters, for example one that creates a table. */
    public void execute(String sql) {
        update(sql);
    }

    /** Returns the number of affected rows. */
    public int update(String sql, Object... parameters) {
        return update(sql, parameters(parameters));
    }

    /** Runs an insert and stores the generated keys in the holder. */
    public int update(String sql, KeyHolder keyHolder, Object... parameters) {
        return update(sql, parameters(parameters), keyHolder, List.of());
    }

    int update(String sql, List<?> parameters) {
        return Math.toIntExact(withConnection((connection, timeout) ->
                connection.update(sql, parameters, timeout)).updateCount());
    }

    int update(String sql, List<?> parameters, KeyHolder keyHolder, List<String> keyColumns) {
        UpdateResult result = withConnection((connection, timeout) ->
                connection.updateReturningKeys(sql, parameters, keyColumns, timeout));
        keyHolder.setKeys(result.generatedKeys());
        return Math.toIntExact(result.updateCount());
    }

    /**
     * Runs a statement once for each element, on the same connection. Use a transaction to run all or
     * none of them, which is also much faster.
     */
    public int[] batchUpdate(String sql, List<Object[]> batch) {
        return withConnection((connection, timeout) -> batch.stream().mapToInt(parameters -> Math.toIntExact(
                connection.update(sql, parameters(parameters), timeout).updateCount())).toArray());
    }

    public <T> List<T> query(String sql, RowMapper<T> mapper, Object... parameters) {
        return queryForList(sql, mapper, parameters(parameters));
    }

    <T> List<T> queryForList(String sql, RowMapper<T> mapper, List<?> parameters) {
        return withConnection((connection, timeout) -> {
            try (ResultSet resultSet = connection.query(sql, parameters, timeout)) {
                var rows = new ArrayList<T>();
                while (resultSet.next()) {
                    rows.add(mapper.mapRow(resultSet, rows.size()));
                }
                return rows;
            }
        });
    }

    /** Returns all rows, each as the type of its only column. */
    public <T> List<T> queryForList(String sql, Class<T> type, Object... parameters) {
        return query(sql, singleColumn(type), parameters);
    }

    /** Returns all rows as maps from the column labels to the values. */
    public List<Map<String, Object>> queryForList(String sql, Object... parameters) {
        return query(sql, JdbcTemplate::toMap, parameters);
    }

    /** @throws IncorrectResultSizeDataAccessException if there is not exactly one row */
    public Map<String, Object> queryForMap(String sql, Object... parameters) {
        return queryForObject(sql, JdbcTemplate::toMap, parameters);
    }

    /** @throws IncorrectResultSizeDataAccessException if there is not exactly one row */
    public <T> T queryForObject(String sql, RowMapper<T> mapper, Object... parameters) {
        return single(query(sql, mapper, parameters));
    }

    /**
     * Returns the only column of the only row, for example a count.
     *
     * @throws IncorrectResultSizeDataAccessException if there is not exactly one row and column
     */
    public <T> T queryForObject(String sql, Class<T> type, Object... parameters) {
        return queryForObject(sql, singleColumn(type), parameters);
    }

    /**
     * Returns the rows while reading them from the database. The stream must be closed, because it
     * keeps the connection until then.
     */
    public <T> Stream<T> queryForStream(String sql, RowMapper<T> mapper, Object... parameters) {
        return stream(sql, mapper, parameters(parameters));
    }

    <T> Stream<T> stream(String sql, RowMapper<T> mapper, List<?> parameters) {
        var transaction = TransactionManager.current(dataSource);
        Connection connection = transaction == null ? dataSource.getConnection() : transaction.connection;
        Runnable release = transaction == null ? connection::close : () -> { };
        ResultSet resultSet;
        try {
            resultSet = connection.query(sql, parameters, timeout(transaction));
        } catch (Throwable e) {
            release.run();
            throw e;
        }
        var rows = new Spliterators.AbstractSpliterator<T>(Long.MAX_VALUE, Spliterator.ORDERED) {
            private int count;

            @Override
            public boolean tryAdvance(Consumer<? super T> action) {
                if (!resultSet.next()) {
                    return false;
                }
                action.accept(mapper.mapRow(resultSet, count++));
                return true;
            }
        };
        return StreamSupport.stream(rows, false).onClose(resultSet::close).onClose(release);
    }

    static <T> T single(List<T> rows) {
        return switch (rows.size()) {
            case 0 -> throw new EmptyResultDataAccessException();
            case 1 -> rows.getFirst();
            default -> throw new IncorrectResultSizeDataAccessException("Expected one row, but there are " + rows.size());
        };
    }

    private static <T> RowMapper<T> singleColumn(Class<T> type) {
        if (!SqlValues.isSimple(type)) {
            throw new InvalidDataAccessApiUsageException("A single column cannot be converted to " + type.getName()
                    + ". Use DataClassRowMapper.of() for classes", null);
        }
        return DataClassRowMapper.forType(type);
    }

    static Map<String, Object> toMap(ResultSet resultSet, int rowNumber) {
        var row = new LinkedHashMap<String, Object>();
        for (int column = 1; column <= resultSet.getColumnCount(); column++) {
            row.putIfAbsent(resultSet.getColumnLabel(column), resultSet.getObject(column));
        }
        return row;
    }

    private static List<Object> parameters(Object... parameters) {
        return convert(Arrays.asList(parameters));
    }

    static List<Object> convert(List<?> parameters) {
        // Not a stream or List.of(), which reject null
        var converted = new ArrayList<Object>(parameters.size());
        for (Object parameter : parameters) {
            converted.add(SqlValues.toParameter(parameter));
        }
        return converted;
    }

    @FunctionalInterface
    private interface ConnectionCallback<T> {
        T run(Connection connection, Duration timeout);
    }

    private <T> T withConnection(ConnectionCallback<T> callback) {
        var transaction = TransactionManager.current(dataSource);
        if (transaction != null) {
            return callback.run(transaction.connection, timeout(transaction));
        }
        try (Connection connection = dataSource.getConnection()) {
            return callback.run(connection, queryTimeout);
        }
    }

    /** Returns the time limit for a statement, which is not longer than what is left of the transaction. */
    private Duration timeout(TransactionManager.Transaction transaction) {
        if (transaction == null || transaction.deadline == null) {
            return queryTimeout;
        }
        Duration remaining = transaction.deadline.remaining();
        if (remaining.isZero()) {
            transaction.rollbackOnly = true;
            throw new QueryTimeoutException("The transaction has exceeded its time limit", null);
        }
        return queryTimeout != null && queryTimeout.compareTo(remaining) < 0 ? queryTimeout : remaining;
    }
}
