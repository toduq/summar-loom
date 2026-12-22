package dev.todaka.summarloom.postgres;

import static org.junit.jupiter.api.Assertions.*;

import dev.todaka.summarloom.context.SummarApplication;
import dev.todaka.summarloom.core.Deadline;
import dev.todaka.summarloom.postgres.sample.AccountService;
import dev.todaka.summarloom.postgres.sample.BankApplication;
import dev.todaka.summarloom.sql.BadSqlGrammarException;
import dev.todaka.summarloom.sql.CannotAcquireLockException;
import dev.todaka.summarloom.sql.CannotGetConnectionException;
import dev.todaka.summarloom.sql.Connection;
import dev.todaka.summarloom.sql.DataAccessException;
import dev.todaka.summarloom.sql.DataAccessResourceFailureException;
import dev.todaka.summarloom.sql.DataIntegrityViolationException;
import dev.todaka.summarloom.sql.DuplicateKeyException;
import dev.todaka.summarloom.sql.InvalidDataAccessApiUsageException;
import dev.todaka.summarloom.sql.Isolation;
import dev.todaka.summarloom.sql.JdbcClient;
import dev.todaka.summarloom.sql.JdbcTemplate;
import dev.todaka.summarloom.sql.KeyHolder;
import dev.todaka.summarloom.sql.PermissionDeniedDataAccessException;
import dev.todaka.summarloom.sql.PooledDataSource;
import dev.todaka.summarloom.sql.QueryTimeoutException;
import dev.todaka.summarloom.sql.TransactionManager;
import dev.todaka.summarloom.sql.TransactionTemplate;
import dev.todaka.summarloom.sql.TypeMismatchDataAccessException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Runs against a real server that uses src/test/docker/pg_hba.conf and a certificate created by
 * certificates.sh. Needs a superuser "test" with the password "secret", and these environment variables:
 *
 * <ul>
 *   <li>SUMMAR_POSTGRES_TEST_URL, such as jdbc:postgresql://127.0.0.1:5432/test
 *   <li>SUMMAR_POSTGRES_TEST_CA, the path of the file ca.pem that certificates.sh has created
 * </ul>
 */
@Timeout(60)
@EnabledIfEnvironmentVariable(named = "SUMMAR_POSTGRES_TEST_URL", matches = ".+")
class PostgresIntegrationTest {

    private static final String URL = System.getenv("SUMMAR_POSTGRES_TEST_URL");

    private static PooledDataSource dataSource;
    private static JdbcTemplate jdbc;
    private static JdbcClient client;
    private static TransactionTemplate transactions;

    @BeforeAll
    static void start() {
        dataSource = PooledDataSource.create(URL, "test", "secret");
        jdbc = new JdbcTemplate(dataSource);
        client = JdbcClient.create(jdbc);
        transactions = new TransactionTemplate(new TransactionManager(dataSource));
        jdbc.execute("DROP TABLE IF EXISTS item");
        jdbc.execute("CREATE TABLE item (id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY, name VARCHAR(50) NOT NULL UNIQUE)");
    }

    @AfterAll
    static void stop() {
        dataSource.close();
    }

    private static Connection connect(String url, String user, String password) {
        return new PostgresDriver().configure(url, user, password).connect(Deadline.after(Duration.ofSeconds(10)));
    }

    private static Connection connect(String parameters) {
        return connect(URL + "?" + parameters, "test", "secret");
    }

    private static Object query(Connection connection, String sql, Object... parameters) {
        try (var result = connection.query(sql, Arrays.asList(parameters), null)) {
            return result.next() ? result.getObject(1) : null;
        }
    }

    @Test
    void readsAndWritesAllTypes() {
        jdbc.execute("DROP TABLE IF EXISTS types");
        jdbc.execute("DROP TYPE IF EXISTS mood");
        jdbc.execute("CREATE TYPE mood AS ENUM ('sad', 'ok')");
        jdbc.execute("""
                CREATE TABLE types (id INT, b BOOLEAN, i2 SMALLINT, i4 INT, i8 BIGINT, f4 REAL, f8 DOUBLE PRECISION,
                  n NUMERIC, n2 NUMERIC(30, 10), da DATE, ti TIME, ts TIMESTAMP, tz TIMESTAMPTZ, iv INTERVAL,
                  c CHAR(5), v VARCHAR(100), t TEXT, by BYTEA, u UUID, js JSON, jb JSONB, en mood, ip INET, bi BIT(3))""");
        var maximum = Arrays.<Object>asList(1, true, (short) 32767, Integer.MAX_VALUE, Long.MAX_VALUE, 1.5f, 1e300,
                new BigDecimal("12345678901234567890123456789.000123400"), new BigDecimal("12345678901234567890.0123456789"),
                LocalDate.of(9999, 12, 31), LocalTime.of(23, 59, 59, 999_999_000),
                LocalDateTime.of(9999, 12, 31, 23, 59, 59, 999_999_000), Instant.parse("2038-01-19T03:14:07.000001Z"),
                Duration.ofHours(1000).plusNanos(1000), "xyz  ", "日本語 😀 '\\\"", "", new byte[] {0, -1, 39},
                java.util.UUID.fromString("01234567-89ab-cdef-0123-456789abcdef"), "{\"a\": [1, null]}", "{\"a\": 1}", "ok",
                "10.0.0.1", "101");
        var minimum = Arrays.<Object>asList(2, false, (short) -32768, Integer.MIN_VALUE, Long.MIN_VALUE,
                Float.NEGATIVE_INFINITY, Double.MIN_VALUE, new BigDecimal("-0.00001"), new BigDecimal("0E-10"),
                LocalDate.of(-4000, 1, 1), LocalTime.MIDNIGHT, LocalDateTime.of(1, 1, 1, 0, 0),
                Instant.parse("-4000-01-01T00:00:00Z"), Duration.ofDays(-3).minusNanos(1000), "     ", "", "x".repeat(70_000),
                new byte[0], new java.util.UUID(0, 0), "null", "null", "sad", "::1", "000");
        var nulls = new ArrayList<Object>(java.util.Collections.nCopies(24, null));
        nulls.set(0, 3);
        // Strings stand for values of any type
        jdbc.batchUpdate("INSERT INTO types VALUES (" + "?, ".repeat(23) + "?)",
                List.of(maximum.toArray(), minimum.toArray(), nulls.toArray()));
        var rows = jdbc.queryForList("SELECT * FROM types WHERE id > ? ORDER BY id", 0);
        assertEquals(3, rows.size());
        for (int row = 0; row < 3; row++) {
            var expected = List.of(maximum, minimum, nulls).get(row);
            var actual = new ArrayList<>(rows.get(row).values());
            for (int i = 0; i < 24; i++) {
                Object value = expected.get(i) instanceof Short number ? Integer.valueOf(number) : expected.get(i);
                assertTrue(java.util.Objects.deepEquals(value, actual.get(i)),
                        "Column " + i + ": " + value + " / " + actual.get(i));
            }
        }
        for (String number : List.of("0", "1", "-1", "10000", "9999.9999", "0.0001", "1E+20", "100000000", "1.0E-9",
                "123456789.987654321", "-10000.00010000")) {
            var expected = new BigDecimal(number);
            var actual = jdbc.queryForObject("SELECT ?", BigDecimal.class, expected);
            assertEquals(0, expected.compareTo(actual), number + " / " + actual);
            assertEquals(Math.max(0, expected.scale()), actual.scale(), number);
        }
        for (String unsupported : List.of("'infinity'::date", "'-infinity'::timestamptz", "'NaN'::numeric",
                "'1 month'::interval", "'24:00'::time", "ARRAY[[1, 2], [3, 4]]")) {
            assertThrows(TypeMismatchDataAccessException.class, () -> jdbc.queryForMap("SELECT " + unsupported));
        }
    }

    @Test
    void supportsArrays() {
        record Tagged(String[] tags, Integer[] numbers) {}
        var row = client.sql("SELECT ARRAY['a', NULL, 'b,c'] AS tags, ?::int[] AS numbers").param(new int[] {1, 2})
                .query(Tagged.class).single();
        assertArrayEquals(new String[] {"a", null, "b,c"}, row.tags());
        assertArrayEquals(new Integer[] {1, 2}, row.numbers());
        for (Object array : List.of(new String[] {"x", null, "\"{}\\,", ""}, new Long[] {1L, null},
                new java.util.UUID[] {new java.util.UUID(1, 2)}, new BigDecimal[] {new BigDecimal("1.50"), null},
                new Boolean[] {true, false}, new Double[0], new LocalDate[] {LocalDate.of(2026, 1, 2)},
                new Instant[] {Instant.parse("2026-01-02T03:04:05.000006Z")})) {
            assertTrue(java.util.Objects.deepEquals(array,
                    jdbc.queryForObject("SELECT ?", array.getClass(), new Object[] {array})), array.getClass().getName());
        }
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM generate_series(1, 5) n WHERE n = ANY(?)", Integer.class,
                (Object) new Integer[] {2, 4, 9}));
    }

    @Test
    void derivesTypesLikeOtherDrivers() {
        // Typed parameters, so that this common pattern works
        assertEquals(1, jdbc.queryForObject("SELECT 1 WHERE ? IS NOT NULL AND 5 > ?", Integer.class, 1, 2L));
        assertEquals(7, jdbc.queryForMap("SELECT ? AS value", 7).get("value"));
        assertEquals("x", jdbc.queryForMap("SELECT ? AS value", "x").get("value"));
        assertEquals(true, jdbc.queryForObject("SELECT '{\"a\": 1}'::jsonb ?? ?", Boolean.class, "a"));
        assertEquals("?", jdbc.queryForObject("SELECT '?'", String.class));
    }

    @Test
    void survivesChangesOfTables() {
        try (var connection = connect("")) {
            connection.update("DROP TABLE IF EXISTS changing", List.of(), null);
            connection.update("CREATE TABLE changing (a INT)", List.of(), null);
            connection.update("INSERT INTO changing VALUES (1)", List.of(), null);
            assertEquals(1, query(connection, "SELECT * FROM changing"));
            connection.update("ALTER TABLE changing ALTER a TYPE TEXT", List.of(), null);
            assertEquals("1", query(connection, "SELECT * FROM changing"));
            connection.update("DEALLOCATE ALL", List.of(), null);
            assertEquals("1", query(connection, "SELECT * FROM changing"));
            connection.update("ALTER TABLE changing ALTER a TYPE INT USING a::int", List.of(), null);
            // Inside a transaction, it cannot be repeated
            connection.begin(Isolation.DEFAULT, false);
            assertThrows(DataAccessException.class, () -> query(connection, "SELECT * FROM changing"));
            connection.rollback();
            assertEquals(1, query(connection, "SELECT * FROM changing"));
        }
    }

    @Test
    void keepsTimestampsWhateverTheTimeZone() {
        jdbc.execute("DROP TABLE IF EXISTS times");
        jdbc.execute("CREATE TABLE times (id INT, ts TIMESTAMPTZ, dt TIMESTAMP, t TIME)");
        var instant = Instant.parse("2026-03-29T01:30:00.123456Z");
        jdbc.update("INSERT INTO times VALUES (1, ?, ?, ?)", instant, instant, LocalTime.of(1, 2, 3, 4000));
        assertEquals(instant, jdbc.queryForObject("SELECT ts FROM times", Instant.class));
        assertEquals(instant, jdbc.queryForObject("SELECT dt FROM times", Instant.class));
        assertEquals(LocalDateTime.parse("2026-03-29T01:30:00.123456"),
                jdbc.queryForObject("SELECT ts FROM times", LocalDateTime.class));
        assertEquals(LocalTime.of(1, 2, 3, 4000), jdbc.queryForObject("SELECT t FROM times", LocalTime.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM times WHERE ts = ?", Integer.class, instant));
        assertTrue(Duration.between(jdbc.queryForObject("SELECT NOW()", Instant.class), Instant.now()).abs()
                .compareTo(Duration.ofMinutes(1)) < 0);

    }

    @Test
    void returnsKeysAndCounts() {
        var holder = new KeyHolder();
        assertEquals(1, client.sql("INSERT INTO item (name) VALUES (:name); ").param("name", "k1").update(holder, "id"));
        long id = holder.getKeyAs(Long.class);
        assertEquals("k1", client.sql("SELECT name FROM item WHERE id = ?").param(id).query(String.class).single());
        assertEquals(2, jdbc.update("INSERT INTO item (name) VALUES (?), (?) -- comment", holder, "k2", "k3"));
        assertEquals(List.of("k2", "k3"), holder.getKeyList().stream().map(key -> key.get("name")).toList());
        assertThrows(InvalidDataAccessApiUsageException.class, holder::getKey);
        assertEquals(1, jdbc.update("UPDATE item SET name = 'k1' WHERE id = ?", id));
        assertEquals(0, jdbc.update("DELETE FROM item WHERE id = ?", -1));
        assertEquals(List.of("k4"), jdbc.queryForList("INSERT INTO item (name) VALUES (?) RETURNING name", String.class, "k4"));
        assertEquals(2, client.sql("SELECT name FROM item WHERE name IN (:names)")
                .param("names", List.of("k2", "k3", "k5")).query(String.class).list().size());
    }

    @Test
    void keepsValuesOutOfErrors() {
        jdbc.update("INSERT INTO item (name) VALUES ('confidential')");
        try (var connection = connect("")) {
            for (String sql : List.of("INSERT INTO item (name) VALUES (?) RETURNING id", "SELECT ?::text::int",
                    "SELECT ?::text::date", "SELECT ?::text::json")) {
                var e = assertThrows(DataIntegrityViolationException.class,
                        () -> query(connection, sql, "confidential"));
                assertFalse(e.getMessage().contains("confidential"), e.getMessage());
            }
        }
    }

    @Test
    void translatesErrorsAndContinues() {
        jdbc.update("INSERT INTO item (name) VALUES ('e')");
        try (var connection = connect("")) {
            var duplicate = assertThrows(DuplicateKeyException.class,
                    () -> connection.update("INSERT INTO item (name) VALUES (?)", List.of("e"), null));
            assertEquals("23505", duplicate.getSqlState());
            assertThrows(DataIntegrityViolationException.class,
                    () -> connection.update("INSERT INTO item (name) VALUES (?)", Arrays.asList((Object) null), null));
            assertThrows(DataIntegrityViolationException.class,
                    () -> connection.update("INSERT INTO item (name) VALUES (?)", List.of("x".repeat(51)), null));
            for (String sql : List.of("SELEC 1", "SELECT * FROM missing", "SELECT missing FROM item")) {
                assertThrows(BadSqlGrammarException.class, () -> connection.query(sql, List.of(), null));
                assertThrows(BadSqlGrammarException.class, () -> connection.query(sql + " LIMIT ?", List.of(1), null));
            }
            // An injected second statement is refused by the server
            assertThrows(BadSqlGrammarException.class, () -> connection.query("SELECT 1; SELECT 2", List.of(), null));
            assertThrows(InvalidDataAccessApiUsageException.class, () -> connection.query("SELECT ?", List.of(1, 2), null));
            assertThrows(InvalidDataAccessApiUsageException.class, () -> connection.update("SELECT 1", List.of(), null));
            assertThrows(InvalidDataAccessApiUsageException.class,
                    () -> connection.query("DELETE FROM item", List.of(), null));
            assertEquals("e", query(connection, "SELECT name FROM item WHERE name = 'e'"), "Refused before running");
            for (Object unsupported : List.of(new Object(), LocalDate.MAX, Instant.MIN, List.of(1))) {
                assertThrows(InvalidDataAccessApiUsageException.class,
                        () -> connection.query("SELECT ?", List.of(unsupported), null));
            }
            assertTrue(connection.isReusable());
            assertThrows(DataAccessException.class, () -> connection.query("COPY item FROM STDIN", List.of(), null));
            assertThrows(DataIntegrityViolationException.class, () -> {
                try (var result = connection.query("SELECT 1 / (3 - n) FROM generate_series(1, 5) n", List.of(), null)) {
                    while (result.next()) {
                        result.getInt(1);
                    }
                }
            });
            assertTrue(connection.isReusable());
            assertEquals(1, query(connection, "SELECT 1"));
        }
        try (var connection = connect("")) {
            assertThrows(DataAccessException.class, () -> connection.update("COPY item FROM STDIN", List.of(), null));
            assertFalse(connection.isReusable());
        }
    }

    @Test
    void keepsTransactionsApart() {
        try (var connection = connect(""); var other = connect("")) {
            connection.begin(Isolation.DEFAULT, false);
            connection.update("INSERT INTO item (name) VALUES ('tx')", List.of(), null);
            assertFalse(connection.isReusable());
            assertEquals(0L, query(other, "SELECT COUNT(*) FROM item WHERE name = 'tx'"));
            other.begin(Isolation.SERIALIZABLE, true);
            assertEquals(0L, query(other, "SELECT COUNT(*) FROM item WHERE name = 'tx'"));
            assertThrows(DataAccessException.class, () -> other.update("DELETE FROM item", List.of(), null));
            other.rollback();
            connection.rollback();
            assertTrue(connection.isReusable());
            // The isolation applied to one transaction only
            other.begin(Isolation.DEFAULT, false);
            assertEquals("read committed", query(other, "SHOW transaction_isolation"));
            other.rollback();
            // An error, after which the server would answer COMMIT with success
            connection.begin(Isolation.DEFAULT, false);
            connection.update("INSERT INTO item (name) VALUES ('tx')", List.of(), null);
            assertThrows(DataAccessException.class, () -> query(connection, "SELECT 1 / 0"));
            assertThrows(DataAccessException.class, () -> query(connection, "SELECT 1"));
            assertThrows(DataAccessException.class, connection::commit);
            assertFalse(connection.isReusable());
            connection.rollback();
            assertTrue(connection.isReusable());
            // An error that occurs only when committing
            connection.update("CREATE TEMPORARY TABLE late (a INT UNIQUE DEFERRABLE INITIALLY DEFERRED)", List.of(), null);
            assertThrows(DuplicateKeyException.class,
                    () -> connection.update("INSERT INTO late VALUES (1), (1)", List.of(), null));
            connection.begin(Isolation.DEFAULT, false);
            connection.update("INSERT INTO late VALUES (1), (1)", List.of(), null);
            assertThrows(DuplicateKeyException.class, connection::commit);
            assertTrue(connection.isReusable());
        }
    }

    @Test
    void doesNotContinueAfterADeadlock() throws Exception {
        jdbc.update("INSERT INTO item (name) VALUES ('d1'), ('d2')");
        try (var a = connect(""); var b = connect(""); var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            a.begin(Isolation.DEFAULT, false);
            b.begin(Isolation.DEFAULT, false);
            String update = "UPDATE item SET name = name WHERE name = ?";
            a.update(update, List.of("d1"), null);
            b.update(update, List.of("d2"), null);
            Future<DataAccessException> blocked = executor.submit(() -> {
                try {
                    a.update(update, List.of("d2"), null);
                    return null;
                } catch (DataAccessException e) {
                    return e;
                }
            });
            DataAccessException failure = null;
            try {
                b.update(update, List.of("d1"), null);
            } catch (DataAccessException e) {
                failure = e;
            }
            Connection victim = failure == null ? a : b;
            assertInstanceOf(CannotAcquireLockException.class, failure == null ? blocked.get() : failure);
            // The transaction is gone. Without this check, the rest of it would be committed on its own
            assertThrows(DataAccessException.class, () -> victim.update(update, List.of("d1"), null));
            assertThrows(DataAccessException.class, victim::commit);
            victim.rollback();
            assertTrue(victim.isReusable());
            blocked.get();
            (victim == a ? b : a).commit();
        }
    }

    @Test
    void stopsStatementsThatTakeTooLong() throws Exception {
        String marker = "marker" + ThreadLocalRandom.current().nextInt(1_000_000);
        try (var connection = connect("")) {
            long start = System.nanoTime();
            assertThrows(QueryTimeoutException.class, () -> connection.query(
                    "SELECT pg_sleep(30)::text /* " + marker + " */", List.of(), Duration.ofMillis(300)));
            assertTrue(System.nanoTime() - start < 5_000_000_000L);
            assertFalse(connection.isReusable());
        }
        assertStopped(marker);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var started = new CountDownLatch(1);
            var thread = new Thread[1];
            var interrupted = executor.submit(() -> {
                thread[0] = Thread.currentThread();
                started.countDown();
                assertThrows(DataAccessResourceFailureException.class,
                        () -> jdbc.queryForList("SELECT pg_sleep(30)::text /* " + marker + " */"));
            });
            started.await();
            Thread.sleep(300);
            thread[0].interrupt();
            interrupted.get();
        }
        assertStopped(marker);
        assertEquals(1, jdbc.queryForObject("SELECT 1", Integer.class));
    }

    private static void assertStopped(String marker) throws InterruptedException {
        for (int i = 0; ; i++) {
            int running = jdbc.queryForObject("SELECT COUNT(*) FROM pg_stat_activity WHERE query LIKE ? "
                    + "AND state = 'active' AND pid <> pg_backend_pid()", Integer.class, "SELECT pg_sleep%" + marker + "%");
            if (running == 0) {
                return;
            }
            assertTrue(i < 50, "The server is still running the statement");
            Thread.sleep(100);
        }
    }

    @Test
    void streamsLargeResults() {
        String numbers = "SELECT i, REPEAT('x', 100) FROM generate_series(1, 50000) i";
        try (var stream = client.sql(numbers).query((row, _) -> row.getInt(1)).stream()) {
            assertEquals(50000L * 50001 / 2, stream.mapToLong(Integer::longValue).sum());
        }
        // Stopped early, in the middle of the response
        try (var stream = client.sql(numbers).query((row, _) -> row.getInt(1)).stream()) {
            assertEquals(3, stream.limit(3).count());
        }
        transactions.executeWithoutResult(_ -> {
            try (var stream = client.sql(numbers + " LIMIT ?").param(500).query((row, _) -> row.getInt(1)).stream()) {
                assertEquals(1, stream.iterator().next());
                assertThrows(InvalidDataAccessApiUsageException.class, () -> jdbc.queryForList("SELECT 1"));
            }
            assertEquals(1, jdbc.queryForObject("SELECT 1", Integer.class));
        });
    }

    @Test
    void transfersPacketsOfAllSizes() {
        jdbc.execute("DROP TABLE IF EXISTS packet");
        jdbc.execute("CREATE TABLE packet (data BYTEA)");
        for (int size : new int[] {0, 1, 8191, 8192, 8193, 1_000_000, 20_000_000}) {
            var bytes = new byte[size];
            ThreadLocalRandom.current().nextBytes(bytes);
            jdbc.execute("DELETE FROM packet");
            jdbc.update("INSERT INTO packet VALUES (?)", (Object) bytes);
            assertArrayEquals(bytes, jdbc.queryForObject("SELECT data FROM packet", byte[].class), "Size " + size);
        }
        try (var connection = connect("maxMessageSize=1000000")) {
            assertThrows(DataAccessResourceFailureException.class,
                    () -> query(connection, "SELECT REPEAT('x', 2000000)"));
        }
    }

    @Test
    void neverMixesUpResponses() throws Exception {
        try (var pool = PooledDataSource.create(URL, "test", "secret", new PooledDataSource.Settings(8,
                Duration.ofSeconds(30), Duration.ofMinutes(1), Duration.ofMinutes(1), Duration.ofSeconds(5)));
                var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var template = new JdbcTemplate(pool);
            List<Future<?>> tasks = IntStream.range(0, 64).<Future<?>>mapToObj(task -> executor.submit(() -> {
                for (int i = 0; i < 100; i++) {
                    String expected = task + "/" + i;
                    int dice = ThreadLocalRandom.current().nextInt(20);
                    if (dice == 0) {
                        Thread.currentThread().interrupt();
                    }
                    try {
                        // Many different statements, so that some leave the cache
                        String sql = "SELECT ?, " + ThreadLocalRandom.current().nextInt(400);
                        assertEquals(expected, template.queryForObject(sql, (row, _) -> row.getString(1), expected));
                        assertEquals(expected, template.queryForObject("SELECT '" + expected + "'", String.class));
                    } catch (DataAccessResourceFailureException e) {
                        assertEquals(0, dice, () -> "Only interruptions may fail: " + e);
                    }
                    Thread.interrupted();
                }
            })).toList();
            for (var task : tasks) {
                task.get();
            }
        }
        assertTrue(jdbc.queryForObject("SELECT COUNT(*) FROM pg_stat_activity WHERE usename = 'test'",
                Integer.class) < 60);
    }

    @Test
    void closesStatementsThatLeaveTheCache() {
        try (var connection = connect("")) {
            for (int i = 0; i < 600; i++) {
                assertEquals(i, query(connection, "SELECT " + i + " + ?", 0));
            }
            query(connection, "SELECT 1");
            assertEquals(256L, query(connection, "SELECT COUNT(*) FROM pg_prepared_statements"));
        }
    }

    @Test
    void authenticates() {
        String url = URL.substring(0, URL.lastIndexOf('/')) + "/test";
        for (String user : List.of("u_scram", "u_md5", "u_cleartext")) {
            jdbc.execute("DROP ROLE IF EXISTS " + user);
            transactions.executeWithoutResult(_ -> {
                jdbc.execute("SET LOCAL password_encryption = '" + (user.equals("u_md5") ? "md5" : "scram-sha-256") + "'");
                jdbc.execute("CREATE ROLE " + user + " LOGIN PASSWORD 'pä:ss\u2168'");
            });
            String password = "pä:ss\u2168";
            if (user.equals("u_cleartext")) {
                var e = assertThrows(CannotGetConnectionException.class,
                        () -> connect(url + "?sslmode=disable", user, password));
                assertTrue(e.getMessage().contains("not sent without TLS"), e.getMessage());
            } else {
                connect(url + "?sslmode=disable", user, password).close();
            }
            connect(url + "?sslmode=require", user, password).close();
            if (user.equals("u_scram")) {
                connect(url + "?channelBinding=require", user, password).close();
                connect(url + "?channelBinding=disable", user, password).close();
            } else {
                assertThrows(CannotGetConnectionException.class,
                        () -> connect(url + "?channelBinding=require", user, password));
            }
            var e = assertThrows(PermissionDeniedDataAccessException.class, () -> connect(url, user, "wrong!"));
            assertFalse(e.getMessage().contains("wrong!"), e.getMessage());
            assertThrows(CannotGetConnectionException.class, () -> connect(url, user, ""));
        }
        assertThrows(DataAccessException.class,
                () -> connect(URL.substring(0, URL.lastIndexOf('/')) + "/missing", "test", "secret"));
    }

    @Test
    void verifiesTheServer() {
        String trust = "&sslrootcert=" + System.getenv("SUMMAR_POSTGRES_TEST_CA");
        String localhost = URL.replace("127.0.0.1", "localhost") + "?sslmode=verify-full";
        for (String url : List.of(URL, URL + "?sslmode=prefer", URL + "?sslmode=require", URL + "?sslmode=verify-ca" + trust,
                localhost + trust)) {
            try (var connection = connect(url, "test", "secret")) {
                assertEquals(true, query(connection, "SELECT ssl FROM pg_stat_ssl WHERE pid = pg_backend_pid()"), url);
            }
        }
        // The certificate is valid for the name localhost only, and its authority is unknown
        for (String url : List.of(URL + "?sslmode=verify-full" + trust, localhost, URL + "?sslmode=verify-ca")) {
            var e = assertThrows(CannotGetConnectionException.class, () -> connect(url, "test", "secret"));
            assertTrue(e.getMessage().contains("Cannot verify the server"), e.getMessage());
        }
    }

    @Test
    void runsTransactionalMethods() {
        jdbc.execute("DROP TABLE IF EXISTS account");
        jdbc.execute("CREATE TABLE account (name VARCHAR(10) PRIMARY KEY, balance BIGINT NOT NULL)");
        jdbc.execute("INSERT INTO account VALUES ('a', 10), ('b', 0)");
        try (var context = SummarApplication.run(BankApplication.class, "--summar.datasource.url=" + URL,
                "--summar.datasource.username=test", "--summar.datasource.password=secret",
                "--summar.datasource.pool.maximum-pool-size=2", "--summar.jdbc.template.query-timeout=5s")) {
            var service = context.getBean(AccountService.class);
            service.transfer("a", "b", 7);
            assertThrows(IllegalStateException.class, () -> service.transfer("a", "b", 7));
            assertEquals(new AccountService.Account("a", 3), service.find("a"));
            assertEquals(new AccountService.Account("b", 7), service.find("b"));
        }
    }
}
