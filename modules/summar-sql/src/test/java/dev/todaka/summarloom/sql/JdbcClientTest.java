package dev.todaka.summarloom.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class JdbcClientTest {

    enum Status { OPEN, DONE }

    record Todo(long id, String title, Status status, Optional<LocalDate> dueDate) {}

    static class Bean {
        private int id;
        private String longName = "default";

        public void setId(int id) {
            this.id = id;
        }

        public void setLongName(String longName) {
            this.longName = longName;
        }
    }

    private final FakeDatabase database = new FakeDatabase();
    private final PooledDataSource dataSource = new PooledDataSource(database, PooledDataSource.Settings.DEFAULT);
    private final JdbcClient client = JdbcClient.create(dataSource);

    @AfterEach
    void close() {
        dataSource.close();
    }

    @Test
    void mapsRows() {
        database.columns = List.of("ID", "title", "status", "due_date");
        database.rows = List.of(Arrays.asList(1, "a", "OPEN", null),
                List.of(2, "b", "DONE", LocalDateTime.of(2026, 1, 2, 0, 0)));
        assertEquals(List.of(new Todo(1, "a", Status.OPEN, Optional.empty()),
                new Todo(2, "b", Status.DONE, Optional.of(LocalDate.of(2026, 1, 2)))),
                client.sql("q").query(Todo.class).list());
        assertThrows(IncorrectResultSizeDataAccessException.class, () -> client.sql("q").query(Todo.class).optional());
        assertThrows(IncorrectResultSizeDataAccessException.class, () -> client.sql("q").query(Long.class).list());
        assertEquals(Map.of("ID", 2, "title", "b", "status", "DONE", "due_date", LocalDateTime.of(2026, 1, 2, 0, 0)),
                client.sql("q").query().listOfRows().get(1));
        try (var stream = client.sql("q").query((row, number) -> number + row.getString("TITLE")).stream()) {
            assertEquals(Optional.of("0a"), stream.findFirst());
        }
        assertEquals("1:close result", database.log.getLast());

        database.rows = List.of();
        assertEquals(Optional.empty(), client.sql("q").query(Todo.class).optional());
        assertThrows(EmptyResultDataAccessException.class, () -> client.sql("q").query(Todo.class).single());

        database.columns = List.of("id", "other");
        database.rows = List.of(List.of(3L, "x"));
        var bean = client.sql("q").query(Bean.class).single();
        assertEquals("3default", bean.id + bean.longName);
        var e = assertThrows(InvalidDataAccessApiUsageException.class, () -> client.sql("q").query(Todo.class).list());
        assertTrue(e.getMessage().contains("'title'"), e.getMessage());
        assertEquals(1, database.opened.get());
    }

    @Test
    void passesParameters() {
        client.sql("a = ? AND b = ?").param(1).param(Status.DONE).query().listOfRows();
        client.sql("a = :a AND b IN (:list) AND c = :a").param("a", Optional.of("x"))
                .params(Map.of("list", List.of(1, 2))).update();
        client.sql("a = :a").param("a", null).update();
        assertEquals(List.of("1:a = ? AND b = ?[1, DONE]", "1:close result",
                "1:a = ? AND b IN (?, ?) AND c = ?[x, 1, 2, x]", "1:a = ?[null]"), database.log);
        var holder = new KeyHolder();
        assertEquals(1, client.sql("insert").update(holder, "id"));
        assertEquals(42, holder.getKeyAs(Integer.class));
        client.sql("insert").update(holder);
        assertEquals(2, holder.getKeys().size());
        assertThrows(InvalidDataAccessApiUsageException.class, holder::getKey);

        assertThrows(InvalidDataAccessApiUsageException.class, () -> client.sql(":a").param("b", 1).update());
        assertThrows(InvalidDataAccessApiUsageException.class, () -> client.sql(":a :b").param("b", 1).update());
        assertThrows(InvalidDataAccessApiUsageException.class, () -> client.sql(":a").param("a", List.of()).update());
        assertThrows(InvalidDataAccessApiUsageException.class,
                () -> client.sql(":a ?").param("a", 1).param(2).update());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '~', value = {
        "a = :x                    | a = ?",
        "':x' = :x                 | ':x' = ?",
        "'it''s :x' = :x           | 'it''s :x' = ?",
        "'it\\' :x' = :x           | 'it\\' :x' = ?",
        "'\\\\' = :x               | '\\\\' = ?",
        "\":x\" = `:x` + :x        | \":x\" = `:x` + ?",
        "/* :x ' */ :x             | /* :x ' */ ?",
        "@v := :x                  | @v := ?",
        "a::text = :x              | a::text = ?",
        "5--:x                     | 5--?",
        "'unclosed :x' :x '        | 'unclosed :x' ? '",
    })
    void replacesNamedParameters(String sql, String expected) {
        assertEquals(expected, NamedSql.parse(sql, SqlSyntax.MYSQL).expand(Map.of("x", 1), new ArrayList<>()));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '~', value = {
        "'it\\' = :x                 | 'it\\' = ?",
        "E'it\\' :x' = :x            | E'it\\' :x' = ?",
        "typE'it\\' = :x             | typE'it\\' = ?",
        "/* /* :x */ :x */ :x        | /* /* :x */ :x */ ?",
        "$$ :x ' $$ = :x             | $$ :x ' $$ = ?",
        "$a$ :x $$ :x $a$ = :x       | $a$ :x $$ :x $a$ = ?",
        "$1 = :x $ :x                | $1 = ? $ ?",
        "a$b$ = :x                   | a$b$ = ?",
        "5--:x                       | 5--:x",
        "a # :x                      | a # ?",
        "a::text = :x                | a::text = ?",
        "\"it\"\":x\" = :x            | \"it\"\":x\" = ?",
    })
    void followsTheSyntaxOfPostgres(String sql, String expected) {
        boolean used = !sql.equals(expected);
        assertEquals(expected, NamedSql.parse(sql, SqlSyntax.POSTGRESQL)
                .expand(used ? Map.of("x", 1) : Map.of(), new ArrayList<>()));
    }

    @Test
    void ignoresParametersInLineComments() {
        assertEquals("a -- :x '\n= ? # :x", NamedSql.parse("a -- :x '\n= :x # :x", SqlSyntax.MYSQL)
                .expand(Map.of("x", 1), new ArrayList<>()));
        assertEquals("a --:x\n= ?", NamedSql.parse("a --:x\n= :x", SqlSyntax.POSTGRESQL).expand(Map.of("x", 1), new ArrayList<>()));
    }

    @Test
    void convertsWithoutLosingInformation() {
        assertEquals(5L, SqlValues.convert(5, long.class));
        assertEquals(5, SqlValues.convert(new BigDecimal("5.00"), Integer.class));
        assertEquals(true, SqlValues.convert(1, boolean.class));
        assertEquals("1.50", SqlValues.convert(new BigDecimal("1.50"), String.class));
        assertEquals(LocalTime.of(1, 2), SqlValues.convert(Duration.ofMinutes(62), LocalTime.class));
        var instant = Instant.parse("2026-01-02T03:04:05Z");
        assertEquals(LocalDateTime.parse("2026-01-02T03:04:05"), SqlValues.convert(instant, LocalDateTime.class));
        assertEquals(OffsetDateTime.parse("2026-01-02T03:04:05Z"), SqlValues.convert(instant, OffsetDateTime.class));
        var uuid = UUID.randomUUID();
        assertEquals(uuid, SqlValues.convert(uuid.toString(), UUID.class));
        assertNull(SqlValues.convert(null, int.class));

        assertMismatch(3_000_000_000L, Integer.class);
        assertMismatch(new BigDecimal("1.5"), Long.class);
        assertMismatch(instant, LocalDate.class);
        assertMismatch(Duration.ofHours(25), LocalTime.class);
        assertMismatch("CLOSED", Status.class);
        assertMismatch("abc", Integer.class);
        assertMismatch(new byte[2], String.class);
        assertMismatch(1, LocalDate.class);
    }

    private static void assertMismatch(Object value, Class<?> type) {
        assertThrows(TypeMismatchDataAccessException.class, () -> SqlValues.convert(value, type));
    }
}
