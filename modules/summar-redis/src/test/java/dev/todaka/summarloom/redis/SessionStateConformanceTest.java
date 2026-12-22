package dev.todaka.summarloom.redis;

import static org.junit.jupiter.api.Assertions.*;

import dev.todaka.summarloom.json.JsonMapper;
import dev.todaka.summarloom.json.JsonProperty;
import dev.todaka.summarloom.redis.SessionState.Phase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Replays traces of specs/redis/session.qnt, which specs/generate-traces.sh creates. */
class SessionStateConformanceTest {

    record Trace(List<State> states) {}

    record Variant(String tag) {}

    record Number(@JsonProperty("#bigint") String text) {
        int value() {
            return Integer.parseInt(text);
        }
    }

    record State(Variant phase, Number pending, boolean watching, String event, Number eventCount, boolean eventFlag) {}

    @Test
    void followsTheSpecification() throws Exception {
        var mapper = new JsonMapper();
        Set<String> events = new HashSet<>();
        List<Path> files;
        try (var list = Files.list(Path.of(getClass().getResource("/traces/session").toURI()))) {
            files = list.sorted().toList();
        }
        assertFalse(files.isEmpty());
        for (Path file : files) {
            var states = mapper.readValue(Files.readAllBytes(file), Trace.class).states();
            var actual = new SessionState();
            for (int i = 0; i < states.size(); i++) {
                State expected = states.get(i);
                String message = file.getFileName() + ", state " + i + " after " + expected.event();
                switch (expected.event()) {
                    // The connection ignores messages, so they do not reach the state
                    case "init", "push" -> { }
                    case "connected" -> actual.connected();
                    case "send" -> actual.send(expected.eventCount().value(), expected.eventFlag());
                    case "reply" -> actual.reply();
                    case "unwatched" -> actual.unwatched();
                    case "giveBack" -> {
                        assertEquals(expected.eventFlag(), actual.isReusable(), message);
                        if (!expected.eventFlag()) {
                            actual.abort();
                        }
                    }
                    case "abort" -> actual.abort();
                    default -> fail("Unknown event " + expected.event());
                }
                assertEquals(expected.phase().tag().toUpperCase(Locale.ROOT), actual.phase().name(), message);
                if (actual.phase() != Phase.CLOSED) {
                    assertEquals(expected.pending().value(), actual.pending(), message);
                    assertEquals(expected.watching(), actual.isWatching(), message);
                }
                events.add(expected.event());
            }
        }
        assertEquals(Set.of("init", "connected", "send", "reply", "unwatched", "push", "giveBack", "abort"), events);
    }

    @Test
    void rejectsTransitionsThatAreNotEnabled() {
        var state = new SessionState();
        assertThrows(IllegalStateException.class, () -> state.send(1, false));
        assertFalse(state.isReusable());
        state.connected();
        assertThrows(IllegalStateException.class, state::connected);
        assertThrows(IllegalStateException.class, state::reply);
        assertThrows(IllegalArgumentException.class, () -> state.send(0, false));
        state.send(2, false);
        assertThrows(IllegalStateException.class, () -> state.send(1, false));
        state.reply();
        assertFalse(state.isReusable());
        assertThrows(IllegalStateException.class, state::unwatched);
        state.reply();
        assertTrue(state.isReusable());
        state.abort();
        assertThrows(IllegalStateException.class, () -> state.send(1, false));
    }
}
