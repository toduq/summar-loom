package dev.todaka.summarloom.mysql;

import static org.junit.jupiter.api.Assertions.*;

import dev.todaka.summarloom.context.SummarApplication;
import dev.todaka.summarloom.core.Deadline;
import dev.todaka.summarloom.mysql.sample.AccountService;
import dev.todaka.summarloom.mysql.sample.BankApplication;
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
 * Runs against a real server. Needs a database user "test" with the password "secret" and all
 * privileges, and these environment variables:
 *
 * <ul>
 *   <li>SUMMAR_MYSQL_TEST_URL, such as jdbc:mysql://127.0.0.1:3306/test
 *   <li>SUMMAR_MYSQL_TEST_CA, the path of the file ca.pem that the server has generated
 * </ul>
 */
@Timeout(60)
@EnabledIfEnvironmentVariable(named = "SUMMAR_MYSQL_TEST_URL", matches = ".+")
class MySqlIntegrationTest {

    private static final String URL = System.getenv("SUMMAR_MYSQL_TEST_URL");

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
        jdbc.execute("CREATE TABLE item (id BIGINT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(50) NOT NULL UNIQUE)");
    }

    @AfterAll
    static void stop() {
        dataSource.close();
    }

    private static Connection connect(String url, String user, String password) {
        return new MySqlDriver().configure(url, user, password).connect(Deadline.after(Duration.ofSeconds(10)));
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
    void readsTheSameValuesFromTextAndBinary() {
        jdbc.execute("DROP TABLE IF EXISTS types");
        jdbc.execute("""
                CREATE TABLE types (id INT, tiny TINYINT, utiny TINYINT UNSIGNED, small SMALLINT, medium MEDIUMINT,
                  umedium MEDIUMINT UNSIGNED, i INT, ui INT UNSIGNED, big BIGINT, ubig BIGINT UNSIGNED, y YEAR,
                  f FLOAT, d DOUBLE, dec1 DECIMAL(30, 10), da DATE, dt DATETIME(6), ts TIMESTAMP(6) NULL, ti TIME(6),
                  b1 BIT(1), b20 BIT(20), b64 BIT(64), c CHAR(5), v VARCHAR(100), t MEDIUMTEXT, vb VARBINARY(100),
                  bl BLOB, js JSON, en ENUM('a', 'b'), st SET('x', 'y'))""");
        var maximum = Arrays.<Object>asList(1, 127, 255, 32767, 8388607, 16777215, Integer.MAX_VALUE, 4294967295L,
                Long.MAX_VALUE, new BigInteger("18446744073709551615"), 2155, 1.5f, 1e300, "12345678901234567890.0123456789",
                LocalDate.of(9999, 12, 31), LocalDateTime.of(9999, 12, 31, 23, 59, 59, 999_999_000),
                Instant.parse("2038-01-19T03:14:07Z"), Duration.ofHours(838).plusMinutes(59).plusSeconds(59), true,
                (1 << 20) - 1, new BigInteger("18446744073709551615"), "xyz", "日本語 😀 '\\\"", "", new byte[] {0, -1, 39},
                new byte[300], "{\"a\": [1, null]}", "b", "x,y");
        var minimum = Arrays.<Object>asList(2, -128, 0, -32768, -8388608, 0, Integer.MIN_VALUE, 0, Long.MIN_VALUE, 0,
                1901, -1.25f, -0.1, new BigDecimal("-0.0000000001"), LocalDate.of(1, 1, 1), LocalDateTime.of(1, 1, 1, 0, 0),
                Instant.parse("1970-01-01T00:00:01.000001Z"), Duration.ofHours(-30).minusNanos(1000), false, 0, 0, "", "", "x".repeat(70_000), new byte[0], new byte[0], "null", "a", "");
        var nulls = new ArrayList<Object>(java.util.Collections.nCopies(29, null));
        nulls.set(0, 3);
        String insert = "INSERT INTO types VALUES (" + "?, ".repeat(28) + "?)";
        jdbc.batchUpdate(insert, List.of(maximum.toArray(), minimum.toArray(), nulls.toArray()));

        var text = jdbc.queryForList("SELECT * FROM types WHERE id > 0 ORDER BY id");
        var binary = jdbc.queryForList("SELECT * FROM types WHERE id > ? ORDER BY id", 0);
        assertEquals(3, text.size());
        for (int row = 0; row < 3; row++) {
            for (String column : text.get(row).keySet()) {
                Object expected = binary.get(row).get(column);
                Object actual = text.get(row).get(column);
                assertTrue(java.util.Objects.deepEquals(expected, actual), column + ": " + expected + " / " + actual);
                assertEquals(expected == null ? null : expected.getClass(), actual == null ? null : actual.getClass());
            }
        }
        var first = binary.get(0);
        for (int i = 0; i < 29; i++) {
            Object expected = List.of(13, 18).contains(i) ? null : maximum.get(i);
            Object actual = List.copyOf(first.values()).get(i);
            if (expected instanceof byte[] bytes) {
                assertArrayEquals(bytes, (byte[]) actual);
            } else if (expected != null) {
                assertEquals(expected.toString(), actual.toString(), "Column " + i);
            }
        }
        assertEquals(new BigDecimal("12345678901234567890.0123456789"), first.get("dec1"));
        assertEquals(true, first.get("b1"));
        assertEquals(minimum.get(17), binary.get(1).get("ti"));
        assertEquals(minimum.get(16), binary.get(1).get("ts"));
        assertEquals("x".repeat(70_000), binary.get(1).get("t"));
        binary.get(2).forEach((column, value) -> assertEquals(column.equals("id") ? 3 : null, value));
    }

    @Test
    void keepsTimestampsWhateverTheTimeZone() {
        jdbc.execute("DROP TABLE IF EXISTS times");
        jdbc.execute("CREATE TABLE times (id INT, ts TIMESTAMP(6) NULL, dt DATETIME(6), t TIME(6))");
        var instant = Instant.parse("2026-03-29T01:30:00.123456Z");
        jdbc.update("INSERT INTO times VALUES (1, ?, ?, ?)", instant, instant, LocalTime.of(1, 2, 3, 4000));
        assertEquals(instant, jdbc.queryForObject("SELECT ts FROM times", Instant.class));
        assertEquals(instant, jdbc.queryForObject("SELECT dt FROM times", Instant.class));
        assertEquals(LocalDateTime.parse("2026-03-29T01:30:00.123456"),
                jdbc.queryForObject("SELECT ts FROM times", LocalDateTime.class));
        assertEquals(LocalTime.of(1, 2, 3, 4000), jdbc.queryForObject("SELECT t FROM times", LocalTime.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM times WHERE ts = ?", Integer.class, instant));
        assertTrue(Duration.between(jdbc.queryForObject("SELECT NOW(6)", Instant.class), Instant.now()).abs()
                .compareTo(Duration.ofMinutes(1)) < 0);

        try (var connection = connect("")) {
            connection.update("SET sql_mode = ''", List.of(), null);
            for (Object[] parameters : new Object[][] {{}, {1}}) {
                try (var result = connection.query("SELECT CAST('0000-00-00' AS DATE), 5" + (parameters.length == 0
                        ? "" : ", ?"), Arrays.asList(parameters), null)) {
                    assertTrue(result.next());
                    // NULL or a zero date, depending on the version of the server; never a wrong date
                    try {
                        assertNull(result.getObject(1));
                    } catch (TypeMismatchDataAccessException _) {
                        assertEquals(5, result.getInt(2));
                    }
                }
            }
            assertTrue(connection.isReusable());
        }
    }

    @Test
    void returnsKeysAndCounts() {
        var holder = new KeyHolder();
        assertEquals(1, client.sql("INSERT INTO item (name) VALUES (:name)").param("name", "k1").update(holder));
        long id = holder.getKeyAs(Long.class);
        assertEquals("k1", client.sql("SELECT name FROM item WHERE id = ?").param(id).query(String.class).single());
        // All matching rows count, whether they change or not
        assertEquals(1, jdbc.update("UPDATE item SET name = 'k1' WHERE id = ?", id));
        assertEquals(0, jdbc.update("DELETE FROM item WHERE id = ?", -1));
        assertEquals(List.of(1, 1), Arrays.stream(jdbc.batchUpdate("INSERT INTO item (name) VALUES (?)",
                List.of(new Object[] {"k2"}, new Object[] {"k3"}))).boxed().toList());
        assertEquals(2, client.sql("SELECT name FROM item WHERE name IN (:names)")
                .param("names", List.of("k2", "k3", "k4")).query(String.class).list().size());
        try (var connection = connect("useAffectedRows=true")) {
            assertEquals(0, connection.update("UPDATE item SET name = 'k1' WHERE id = ?", List.of(id), null).updateCount());
        }
    }

    @Test
    void keepsValuesOutOfErrors() {
        jdbc.update("INSERT INTO item (name) VALUES ('confidential')");
        jdbc.execute("DROP TABLE IF EXISTS typed");
        jdbc.execute("CREATE TABLE typed (n INT, d DATE, u BINARY(16))");
        try (var connection = connect("")) {
            for (String sql : List.of("INSERT INTO item (name) VALUES (?)", "INSERT INTO typed (n) VALUES (?)",
                    "INSERT INTO typed (d) VALUES (?)", "INSERT INTO typed (u) VALUES (uuid_to_bin(?))",
                    "INSERT INTO typed (n) VALUES (CAST(? AS SIGNED))")) {
                var e = assertThrows(DataAccessException.class,
                        () -> connection.update(sql, List.of("confidential"), null));
                assertTrue(e.getMessage().contains("'...'"), e.getMessage());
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
            assertEquals(1062, duplicate.getErrorCode());
            assertEquals("23000", duplicate.getSqlState());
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
            for (Object unsupported : List.of(new Object(), Double.NaN, Duration.ofHours(839), LocalDate.of(10000, 1, 1))) {
                assertThrows(InvalidDataAccessApiUsageException.class,
                        () -> connection.query("SELECT ?", List.of(unsupported), null));
            }
            assertTrue(connection.isReusable());
            assertEquals(1L, query(connection, "SELECT 1"));
        }
    }

    @Test
    void keepsTransactionsApart() {
        try (var connection = connect(""); var other = connect("")) {
            connection.begin(Isolation.DEFAULT, false);
            connection.update("INSERT INTO item (name) VALUES ('tx')", List.of(), null);
            assertFalse(connection.isReusable());
            assertEquals(0L, query(other, "SELECT COUNT(*) FROM item WHERE name = 'tx'"));
            other.begin(Isolation.READ_UNCOMMITTED, true);
            assertEquals(1L, query(other, "SELECT COUNT(*) FROM item WHERE name = 'tx'"));
            assertThrows(DataAccessException.class, () -> other.update("DELETE FROM item", List.of(), null));
            other.commit();
            connection.rollback();
            assertTrue(connection.isReusable());
            // The isolation applied to one transaction only
            other.begin(Isolation.DEFAULT, false);
            assertEquals("REPEATABLE-READ", query(other, "SELECT @@transaction_isolation"));
            other.rollback();
            // Changes of the session that would affect the next user
            other.update("SET autocommit = 0", List.of(), null);
            assertFalse(other.isReusable());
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
                    "SELECT SLEEP(30) /* " + marker + " */", List.of(), Duration.ofMillis(300)));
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
                        () -> jdbc.queryForList("SELECT SLEEP(30) /* " + marker + " */"));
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
            int running = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.processlist "
                    + "WHERE info LIKE ? AND id <> CONNECTION_ID()", Integer.class, "SELECT SLEEP%" + marker + "%");
            if (running == 0) {
                return;
            }
            assertTrue(i < 50, "The server is still running the statement");
            Thread.sleep(100);
        }
    }

    @Test
    void streamsLargeResults() {
        String numbers = "WITH RECURSIVE n (i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 50000) "
                + "SELECT /*+ SET_VAR(cte_max_recursion_depth = 100000) */ i, REPEAT('x', 100) FROM n";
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
        jdbc.execute("CREATE TABLE packet (data LONGBLOB)");
        // Around the limits at which the encoding changes
        for (int size : new int[] {0, 1, 250, 251, 252, 65535, 65536, 0xffffff - 20, 0xffffff - 5, 0xffffff - 4,
            0xffffff, 0xffffff + 1, 20_000_000}) {
            var bytes = new byte[size];
            ThreadLocalRandom.current().nextBytes(bytes);
            jdbc.execute("DELETE FROM packet");
            jdbc.update("INSERT INTO packet VALUES (?)", (Object) bytes);
            assertArrayEquals(bytes, jdbc.queryForObject("SELECT data FROM packet", byte[].class), "Size " + size);
        }
        try (var connection = connect("maxAllowedPacket=1000000")) {
            assertThrows(DataAccessResourceFailureException.class,
                    () -> query(connection, "SELECT REPEAT('x', 2000000)"));
        }
        assertThrows(InvalidDataAccessApiUsageException.class, () -> jdbc.queryForList("SELECT ?", (Object) new byte[70_000_000]));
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
        assertTrue(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.processlist WHERE user = 'test'",
                Integer.class) < 60);
    }

    @Test
    void closesStatementsThatLeaveTheCache() {
        try (var connection = connect("")) {
            for (int i = 0; i < 600; i++) {
                assertEquals((long) i, query(connection, "SELECT " + i + " + ?", 0));
            }
            query(connection, "SELECT 1");
            Object count;
            try (var result = connection.query("SHOW SESSION STATUS LIKE 'Com_stmt_close'", List.of(), null)) {
                assertTrue(result.next());
                count = result.getObject(2);
            }
            assertEquals("344", count);
        }
    }

    @Test
    void authenticates() {
        for (var user : Map.of("u_sha2", "caching_sha2_password", "u_native", "mysql_native_password").entrySet()) {
            jdbc.execute("DROP USER IF EXISTS " + user.getKey());
            try {
                jdbc.execute("CREATE USER " + user.getKey() + " IDENTIFIED WITH " + user.getValue() + " BY 'pä:ss'");
            } catch (DataAccessException e) {
                // Removed in MySQL 9, and disabled by default in 8.4
                assertEquals("u_native", user.getKey());
                continue;
            }
            String url = URL.substring(0, URL.lastIndexOf('/'));
            String plain = url + "?sslMode=DISABLED";
            if (user.getKey().equals("u_sha2")) {
                // The server does not know the password yet, so it asks for it
                var e = assertThrows(CannotGetConnectionException.class,
                        () -> connect(plain, user.getKey(), "pä:ss"));
                assertTrue(e.getMessage().contains("allowPublicKeyRetrieval"), e.getMessage());
                connect(plain + "&allowPublicKeyRetrieval=true", user.getKey(), "pä:ss").close();
                // Now it does
                connect(plain, user.getKey(), "pä:ss").close();
                jdbc.execute("FLUSH PRIVILEGES");
                connect(url + "?sslMode=REQUIRED", user.getKey(), "pä:ss").close();
            } else {
                connect(plain, user.getKey(), "pä:ss").close();
            }
            for (String wrong : List.of("wrong", "")) {
                var e = assertThrows(PermissionDeniedDataAccessException.class,
                        () -> connect(url, user.getKey(), wrong));
                assertFalse(e.getMessage().contains("wrong"), e.getMessage());
            }
        }
    }

    @Test
    void verifiesTheServer() {
        String ca = System.getenv("SUMMAR_MYSQL_TEST_CA");
        String trust = "&trustCertificateKeyStoreType=PEM&trustCertificateKeyStoreUrl=" + ca;
        for (String parameters : List.of("", "sslMode=PREFERRED", "sslMode=REQUIRED", "sslMode=VERIFY_CA" + trust)) {
            try (var connection = connect(parameters);
                    var result = connection.query("SHOW SESSION STATUS LIKE 'Ssl_cipher'", List.of(), null)) {
                assertTrue(result.next());
                assertFalse(result.getString(2).isEmpty(), parameters);
            }
        }
        // The generated certificate has no usable host name and an unknown authority
        for (String parameters : List.of("sslMode=VERIFY_IDENTITY" + trust, "sslMode=VERIFY_CA")) {
            var e = assertThrows(CannotGetConnectionException.class, () -> connect(parameters));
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
