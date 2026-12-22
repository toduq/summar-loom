package dev.todaka.summarloom.sql;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Runs SQL statements with a fluent API and named parameters. Takes part in the transaction of the
 * current thread. Named like its counterpart in Spring, although it does not use JDBC.
 *
 * <pre>{@code
 * List<Todo> todos = jdbcClient.sql("SELECT * FROM todo WHERE done = :done")
 *         .param("done", false)
 *         .query(Todo.class)
 *         .list();
 * }</pre>
 */
public final class JdbcClient {

    private final JdbcTemplate template;

    private JdbcClient(JdbcTemplate template) {
        this.template = template;
    }

    public static JdbcClient create(DataSource dataSource) {
        return create(new JdbcTemplate(dataSource));
    }

    public static JdbcClient create(JdbcTemplate template) {
        return new JdbcClient(template);
    }

    /** Starts a statement, whose parameters are either all named, as in {@code :name}, or question marks. */
    public StatementSpec sql(String sql) {
        return new StatementSpec(sql);
    }

    public final class StatementSpec {

        private final String sql;
        private final Map<String, Object> named = new HashMap<>();
        private final List<Object> positional = new ArrayList<>();

        private StatementSpec(String sql) {
            this.sql = sql;
        }

        /** Sets the value of the next question mark. */
        public StatementSpec param(Object value) {
            positional.add(value);
            return this;
        }

        /** Sets the value of a named parameter. Collections stand for a list of values. */
        public StatementSpec param(String name, Object value) {
            named.put(name, value);
            return this;
        }

        /** Sets the values of the next question marks. */
        public StatementSpec params(Object... values) {
            positional.addAll(Arrays.asList(values));
            return this;
        }

        /** Sets the values of the next question marks. */
        public StatementSpec params(List<?> values) {
            positional.addAll(values);
            return this;
        }

        /** Sets the values of named parameters. */
        public StatementSpec params(Map<String, ?> values) {
            named.putAll(values);
            return this;
        }

        /** Maps the rows to a record or class by name, or a single column to a type such as String. */
        public <T> MappedQuerySpec<T> query(Class<T> type) {
            return query(DataClassRowMapper.forType(type));
        }

        public <T> MappedQuerySpec<T> query(RowMapper<T> mapper) {
            var parameters = new ArrayList<Object>();
            return new MappedQuerySpec<>(prepare(parameters), JdbcTemplate.convert(parameters), mapper);
        }

        /** Returns the rows as maps, or a single column with the type that fits it best. */
        public ResultQuerySpec query() {
            return new ResultQuerySpec(this);
        }

        /** Runs the statement and returns the number of affected rows. */
        public int update() {
            var parameters = new ArrayList<Object>();
            return template.update(prepare(parameters), JdbcTemplate.convert(parameters));
        }

        /**
         * Runs an insert and stores the generated keys in the holder.
         *
         * @param keyColumnNames the columns to return, which PostgreSQL needs to know
         */
        public int update(KeyHolder keyHolder, String... keyColumnNames) {
            var parameters = new ArrayList<Object>();
            return template.update(prepare(parameters), JdbcTemplate.convert(parameters), keyHolder,
                    List.of(keyColumnNames));
        }

        private String prepare(List<Object> parameters) {
            if (named.isEmpty()) {
                parameters.addAll(positional);
                return sql;
            }
            if (!positional.isEmpty()) {
                throw new InvalidDataAccessApiUsageException(
                        "Named parameters and question marks cannot be used together", null);
            }
            return NamedSql.parse(sql, template.dataSource().syntax()).expand(named, parameters);
        }
    }

    public final class MappedQuerySpec<T> {

        private final String sql;
        private final List<Object> parameters;
        private final RowMapper<T> mapper;

        private MappedQuerySpec(String sql, List<Object> parameters, RowMapper<T> mapper) {
            this.sql = sql;
            this.parameters = parameters;
            this.mapper = mapper;
        }

        public List<T> list() {
            return template.queryForList(sql, mapper, parameters);
        }

        public Set<T> set() {
            return new LinkedHashSet<>(list());
        }

        /** Returns the rows while reading them. The stream must be closed. */
        public Stream<T> stream() {
            return template.stream(sql, mapper, parameters);
        }

        /** @throws IncorrectResultSizeDataAccessException if there is not exactly one row */
        public T single() {
            return JdbcTemplate.single(list());
        }

        /** @throws IncorrectResultSizeDataAccessException if there is more than one row */
        public Optional<T> optional() {
            List<T> rows = list();
            return rows.isEmpty() ? Optional.empty() : Optional.ofNullable(JdbcTemplate.single(rows));
        }
    }

    public static final class ResultQuerySpec {

        private final StatementSpec statement;

        private ResultQuerySpec(StatementSpec statement) {
            this.statement = statement;
        }

        public List<Map<String, Object>> listOfRows() {
            return statement.query(JdbcTemplate::toMap).list();
        }

        /** @throws IncorrectResultSizeDataAccessException if there is not exactly one row */
        public Map<String, Object> singleRow() {
            return statement.query(JdbcTemplate::toMap).single();
        }

        public List<Object> singleColumn() {
            return statement.query(Object.class).list();
        }

        /** @throws IncorrectResultSizeDataAccessException if there is not exactly one row */
        public Object singleValue() {
            return statement.query(Object.class).single();
        }
    }
}
