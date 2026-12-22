package dev.todaka.summarloom.web;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class MemorySessionRepositoryTest {

    private static final Duration TIMEOUT = Duration.ofNanos(10);

    // Close to an overflow, which System.nanoTime() allows
    private final AtomicLong clock = new AtomicLong(Long.MAX_VALUE - 12);
    private final MemorySessionRepository repository = new MemorySessionRepository(2, clock::get);

    @Test
    void forgetsSessionsThatAreNotUsed() {
        repository.create("a", Map.of("x", "1"), TIMEOUT);
        repository.create("b", Map.of(), TIMEOUT);
        clock.addAndGet(9);
        assertEquals(Optional.of(Map.of("x", "1")), repository.find("a", TIMEOUT));
        clock.addAndGet(1);
        assertFalse(repository.update("b", "x", "1"));
        assertEquals(Optional.empty(), repository.find("b", TIMEOUT));
        assertEquals(1, repository.size(), "Frees the memory");
        clock.addAndGet(8);
        assertTrue(repository.update("a", "y", "2"));
        clock.addAndGet(1);
        assertEquals(Optional.empty(), repository.delete("a"), "Changes do not extend the session");
    }

    @Test
    void refusesMoreSessionsThanAllowed() {
        repository.create("a", Map.of(), TIMEOUT);
        clock.addAndGet(5);
        repository.create("b", Map.of(), TIMEOUT);
        assertThrows(ResponseStatusException.class, () -> repository.create("c", Map.of(), TIMEOUT));
        assertTrue(repository.find("b", TIMEOUT).isPresent(), "Others are not affected");
        clock.addAndGet(5);
        repository.create("c", Map.of(), TIMEOUT);
        assertEquals(2, repository.size());
        assertEquals(Optional.empty(), repository.find("a", TIMEOUT));
    }

    @Test
    void doesNotCreateEndedSessionsAgain() {
        repository.create("a", Map.of("x", "1", "y", "2"), TIMEOUT);
        assertTrue(repository.update("a", "x", null));
        assertEquals(Optional.of(Map.of("y", "2")), repository.delete("a"));
        assertEquals(Optional.empty(), repository.delete("a"));
        assertFalse(repository.update("a", "x", "1"));
        assertEquals(0, repository.size());
    }
}
