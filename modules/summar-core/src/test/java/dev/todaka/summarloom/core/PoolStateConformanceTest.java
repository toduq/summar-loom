package dev.todaka.summarloom.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.todaka.summarloom.json.JsonMapper;
import dev.todaka.summarloom.core.PoolState.Claim;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Replays traces of specs/core/pool.qnt, which specs/generate-traces.sh creates. */
class PoolStateConformanceTest {

    private static final int SLOTS = 2;

    private PoolState<Object> pool;
    private final Map<Integer, Claim<Object>> claims = new HashMap<>();
    /** The connection in each slot of the model. */
    private final Map<Integer, Object> connections = new HashMap<>();

    @SuppressWarnings("unchecked") // The format of the traces is fixed
    private static <T> T get(Map<?, ?> map, String key) {
        return (T) map.get(key);
    }

    private static int number(Map<?, ?> state, String key) {
        return Integer.parseInt(get(get(state, key), "#bigint"));
    }

    /** Returns the entries of a map from numbers to variants, such as 1 -> Holding2. */
    private static Map<Integer, String> variants(Map<?, ?> state, String key) {
        var result = new HashMap<Integer, String>();
        for (List<Map<?, ?>> entry : PoolStateConformanceTest.<List<List<Map<?, ?>>>>get(get(state, key), "#map")) {
            Map<?, ?> value = get(entry.get(1), "value");
            result.put(Integer.parseInt(get(entry.get(0), "#bigint")),
                    get(entry.get(1), "tag") + (value.containsKey("#bigint") ? value.get("#bigint").toString() : ""));
        }
        return result;
    }

    @Test
    void followsTheSpecification() throws Exception {
        var mapper = new JsonMapper();
        Set<String> events = new HashSet<>();
        List<Path> files;
        try (var list = Files.list(Path.of(getClass().getResource("/traces/pool").toURI()))) {
            files = list.sorted().toList();
        }
        assertFalse(files.isEmpty());
        for (Path file : files) {
            Map<?, ?> trace = mapper.readValue(Files.readAllBytes(file), Map.class);
            pool = new PoolState<>(SLOTS);
            claims.clear();
            connections.clear();
            List<Map<?, ?>> states = get(trace, "states");
            for (int i = 0; i < states.size(); i++) {
                Map<?, ?> state = states.get(i);
                String event = get(state, "event");
                events.add(event);
                apply(event, number(state, "eventTask"), number(state, "eventSlot"));
                compare(state, file.getFileName() + ", state " + i + " after " + event);
            }
        }
        assertEquals(Set.of("init", "acquireIdle", "acquireSlot", "wait", "opened", "openFailed", "use", "complete",
                "release", "discard", "giveUp", "close"), events);
    }

    private void apply(String event, int task, int slot) {
        Claim<Object> claim = claims.get(task);
        switch (event) {
            // Whether a connection is dirty is known only to its driver
            case "init", "use", "complete" -> { }
            case "acquireSlot", "wait" -> claims.put(task, pool.acquire());
            case "acquireIdle" -> {
                // Alternates between the two ways to acquire an idle connection
                claims.put(task, task % 2 == 0 ? pool.acquire() : pool.acquireIdle(_ -> true));
                // The model allows any idle connection. If the pool took another one, swap the slots
                Object taken = claims.get(task).connection();
                connections.entrySet().stream().filter(entry -> entry.getValue() == taken).findFirst().orElseThrow()
                        .setValue(connections.get(slot));
                connections.put(slot, taken);
            }
            case "opened" -> {
                connections.put(slot, new Object());
                pool.opened(claim, connections.get(slot));
            }
            case "openFailed" -> pool.openFailed(claim);
            case "release" -> pool.release(claim);
            case "discard" -> {
                connections.remove(slot);
                pool.discard(claim);
            }
            case "giveUp" -> pool.giveUp(claim);
            case "close" -> pool.close(new ArrayList<>()).forEach(connections.values()::remove);
            default -> fail("Unknown event " + event);
        }
    }

    private void compare(Map<?, ?> state, String message) {
        var slots = variants(state, "slots").values();
        assertEquals(slots.stream().filter(slot -> !slot.equals("Free")).count(), pool.size(), message);
        assertEquals(slots.stream().filter(slot -> slot.equals("Idle")).count(), pool.idleCount(), message);
        assertEquals(PoolStateConformanceTest.<List<?>>get(state, "queue").size(), pool.waitingCount(), message);
        assertEquals(state.get("closed"), pool.isClosed(), message);
        variants(state, "tasks").forEach((task, expected) -> {
            Claim<Object> claim = claims.get(task);
            String actual = claim == null ? "Never" : switch (claim.status()) {
                case WAITING -> "Waiting";
                case CONNECTING -> "Connecting";
                case HOLDING -> "Holding" + connections.entrySet().stream()
                        .filter(entry -> entry.getValue() == claim.connection()).findFirst().orElseThrow().getKey();
                case FAILED -> "Failed";
                case DONE -> "Done";
            };
            // The slot in which a connection is opened has no counterpart in the implementation
            assertEquals(expected.replaceFirst("(Connecting)\\d", "$1"), actual, message + ", task " + task);
        });
    }

    @Test
    void rejectsTransitionsThatAreNotEnabled() {
        var pool = new PoolState<String>(1);
        var first = pool.acquire();
        var second = pool.acquire();
        assertThrows(IllegalStateException.class, () -> pool.release(first));
        assertThrows(IllegalStateException.class, () -> pool.opened(second, "b"));
        pool.opened(first, "a");
        assertThrows(IllegalStateException.class, () -> pool.giveUp(first));
        assertSame(second, pool.release(first));
        assertThrows(IllegalStateException.class, () -> pool.release(first));
        pool.close(new ArrayList<>());
        assertThrows(IllegalStateException.class, () -> pool.release(second));
        assertThrows(IllegalStateException.class, pool::acquire);
        assertNull(pool.discard(second));
        assertEquals(0, pool.size());
    }
}
