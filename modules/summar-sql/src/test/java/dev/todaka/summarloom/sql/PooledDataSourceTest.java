package dev.todaka.summarloom.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class PooledDataSourceTest {

    private final FakeDatabase database = new FakeDatabase();

    private PooledDataSource pool(int size, Duration connectionTimeout) {
        return new PooledDataSource(database, new PooledDataSource.Settings(size, connectionTimeout,
                Duration.ofMinutes(10), Duration.ofMinutes(30), Duration.ofSeconds(1)));
    }

    @Test
    void sharesConnectionsWithoutConflicts() throws Exception {
        try (var pool = pool(5, Duration.ofSeconds(20)); var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> tasks = IntStream.range(0, 200).<Future<?>>mapToObj(_ -> executor.submit(() -> {
                for (int i = 0; i < 50; i++) {
                    try (var connection = pool.getConnection()) {
                        int dice = ThreadLocalRandom.current().nextInt(40);
                        if (dice == 0) {
                            // Returned with an open transaction, so it must not be reused
                            connection.begin(Isolation.DEFAULT, false);
                        } else if (dice == 1) {
                            assertThrows(DataAccessException.class, () -> connection.update("break", List.of(), null));
                        } else {
                            connection.update("x", List.of(), null);
                            Thread.yield();
                        }
                    }
                }
            })).toList();
            for (var task : tasks) {
                task.get();
            }
            assertTrue(database.maxOpen.get() <= 5, "opened " + database.maxOpen);
        }
        assertEquals(0, database.open.get());
        for (int id = 1; id <= database.opened.get(); id++) {
            String prefix = id + ":";
            var entries = database.log.stream().filter(entry -> entry.startsWith(prefix)).toList();
            for (String last : List.of("begin DEFAULT", "break[]")) {
                int index = entries.indexOf(prefix + last);
                assertTrue(index < 0 || index == entries.size() - 1, "Reused after " + last);
            }
        }
    }

    @Test
    void failsIfNoConnectionBecomesAvailable() throws Exception {
        try (var pool = pool(1, Duration.ofMillis(200))) {
            var connection = pool.getConnection();
            var e = assertThrows(CannotGetConnectionException.class, pool::getConnection);
            assertTrue(e.getMessage().contains("PT0.2S"), e.getMessage());
            connection.close();
            connection.close();
            assertThrows(InvalidDataAccessApiUsageException.class, () -> connection.update("x", List.of(), null));
            pool.getConnection().close();
            assertEquals(1, database.opened.get());
        }
    }

    @Test
    void passesTheSlotOnIfConnectingFails() throws Exception {
        try (var pool = pool(1, Duration.ofSeconds(10))) {
            database.connectFailure = new CannotGetConnectionException("refused", null);
            for (int i = 0; i < 3; i++) {
                assertEquals("refused", assertThrows(DataAccessException.class, pool::getConnection).getMessage());
            }
            database.connectFailure = null;
            pool.getConnection().close();
        }
    }

    @Test
    void replacesBrokenConnections() throws Exception {
        try (var pool = pool(1, Duration.ofSeconds(10))) {
            pool.getConnection().close();
            Thread.sleep(600);
            database.valid = false;
            pool.getConnection().close();
            assertEquals(2, database.opened.get());
            assertEquals(1, database.open.get());
        }
    }

    @Test
    void stopsWaitingWhenInterruptedOrClosed() throws Exception {
        var pool = pool(1, Duration.ofSeconds(20));
        var connection = pool.getConnection();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var interrupted = executor.submit(() -> {
                Thread.currentThread().interrupt();
                return assertThrows(CannotGetConnectionException.class, pool::getConnection).getMessage();
            });
            assertTrue(interrupted.get().startsWith("Interrupted"));
            var refused = executor.submit(() ->
                    assertThrows(CannotGetConnectionException.class, pool::getConnection).getMessage());
            Thread.sleep(100);
            pool.close();
            assertEquals("The connection pool is closed", refused.get());
        }
        assertEquals(1, database.open.get());
        connection.close();
        assertEquals(0, database.open.get());
    }
}
