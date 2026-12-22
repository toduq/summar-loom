package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.HttpStatus;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.LongSupplier;

/** Keeps sessions in memory. They are lost when the application stops. */
final class MemorySessionRepository implements SessionRepository {

    private record Entry(Map<String, String> attributes, long lastUse, long timeout) {
        boolean isExpired(long now) {
            return now - lastUse >= timeout;
        }
    }

    private final int maxSessions;
    private final LongSupplier clock;
    /** The session that was not used for the longest time comes first. */
    private final LinkedHashMap<String, Entry> sessions = new LinkedHashMap<>();

    /** @param clock returns nanoseconds, like {@link System#nanoTime} */
    MemorySessionRepository(int maxSessions, LongSupplier clock) {
        this.maxSessions = maxSessions;
        this.clock = clock;
    }

    @Override
    public synchronized void create(String key, Map<String, String> attributes, Duration timeout) {
        long now = clock.getAsLong();
        removeExpired(now);
        if (sessions.size() >= maxSessions) {
            // Dropping another session instead would allow a client to end those of all others
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Too many sessions");
        }
        sessions.put(key, new Entry(new HashMap<>(attributes), now, timeout.toNanos()));
    }

    @Override
    public synchronized Optional<Map<String, String>> find(String key, Duration timeout) {
        long now = clock.getAsLong();
        removeExpired(now);
        // Removing it first moves it to the end
        Entry entry = sessions.remove(key);
        if (entry == null || entry.isExpired(now)) {
            return Optional.empty();
        }
        sessions.put(key, new Entry(entry.attributes, now, timeout.toNanos()));
        return Optional.of(Map.copyOf(entry.attributes));
    }

    @Override
    public synchronized boolean update(String key, String name, String value) {
        Entry entry = sessions.get(key);
        if (entry == null || entry.isExpired(clock.getAsLong())) {
            return false;
        }
        if (value == null) {
            entry.attributes.remove(name);
        } else {
            entry.attributes.put(name, value);
        }
        return true;
    }

    @Override
    public synchronized Optional<Map<String, String>> delete(String key) {
        Entry entry = sessions.remove(key);
        return entry == null || entry.isExpired(clock.getAsLong())
                ? Optional.empty() : Optional.of(Map.copyOf(entry.attributes));
    }

    synchronized int size() {
        return sessions.size();
    }

    private void removeExpired(long now) {
        // All sessions have the same timeout, so that the first ones expire first
        var entries = sessions.values().iterator();
        while (entries.hasNext() && entries.next().isExpired(now)) {
            entries.remove();
        }
    }
}
