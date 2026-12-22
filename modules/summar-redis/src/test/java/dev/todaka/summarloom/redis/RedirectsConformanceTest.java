package dev.todaka.summarloom.redis;

import static org.junit.jupiter.api.Assertions.*;

import dev.todaka.summarloom.json.JsonMapper;
import dev.todaka.summarloom.json.JsonProperty;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Replays traces of specs/redis/cluster.qnt, which specs/generate-traces.sh creates. */
class RedirectsConformanceTest {

    /** As in the specification. */
    private static final int MAX_REDIRECTS = 5;

    record Trace(List<State> states) {}

    record Variant(String tag) {}

    record Number(@JsonProperty("#bigint") String text) {
        int value() {
            return Integer.parseInt(text);
        }
    }

    record State(Variant phase, Number known, Number target, boolean asking, Number redirects, String event,
            Number eventNode, boolean eventFlag) {}

    private static RedisNode node(Number number) {
        return new RedisNode("node", number.value());
    }

    @Test
    void followsTheSpecification() throws Exception {
        var mapper = new JsonMapper();
        Set<String> events = new HashSet<>();
        boolean limitReached = false;
        List<Path> files;
        try (var list = Files.list(Path.of(getClass().getResource("/traces/cluster").toURI()))) {
            files = list.sorted().toList();
        }
        assertFalse(files.isEmpty());
        for (Path file : files) {
            var states = mapper.readValue(Files.readAllBytes(file), Trace.class).states();
            var actual = new Redirects(node(states.getFirst().known()), MAX_REDIRECTS);
            for (int i = 0; i < states.size(); i++) {
                State expected = states.get(i);
                RedisNode node = node(expected.eventNode());
                boolean again = expected.eventFlag();
                String message = file.getFileName() + ", state " + i + " after " + expected.event();
                switch (expected.event()) {
                    case "init" -> { }
                    case "ok" -> actual.ok();
                    case "moved" -> assertEquals(again, actual.moved(node), message);
                    case "ask" -> assertEquals(again, actual.ask(node), message);
                    case "tryAgain" -> assertEquals(again, actual.tryAgain(), message);
                    case "unreachable" -> assertEquals(again, actual.restart(node), message);
                    case "refused" -> actual.refused();
                    case "lost" -> actual.lost();
                    default -> fail("Unknown event " + expected.event());
                }
                assertEquals(expected.phase().tag().toUpperCase(Locale.ROOT), actual.phase().name(), message);
                assertEquals(node(expected.known()), actual.known(), message);
                assertEquals(node(expected.target()), actual.target(), message);
                assertEquals(expected.asking(), actual.isAsking(), message);
                assertEquals(expected.redirects().value(), actual.count(), message);
                events.add(expected.event());
                limitReached |= i > 0 && expected.phase().tag().equals("Failed") && !expected.event().equals("refused");
            }
        }
        assertEquals(Set.of("init", "ok", "moved", "ask", "tryAgain", "unreachable", "refused", "lost"), events);
        assertTrue(limitReached);
    }

    @Test
    void neverSendsACommandAgainAfterItHasEnded() {
        var node = new RedisNode("a", 1);
        var lost = new Redirects(node, MAX_REDIRECTS);
        lost.lost();
        assertThrows(IllegalStateException.class, lost::tryAgain);
        assertThrows(IllegalStateException.class, () -> lost.moved(node));
        var done = new Redirects(node, MAX_REDIRECTS);
        done.ok();
        assertThrows(IllegalStateException.class, () -> done.ask(node));
        var limited = new Redirects(node, 0);
        assertFalse(limited.tryAgain());
        assertThrows(IllegalStateException.class, limited::ok);
    }
}
