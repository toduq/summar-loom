package dev.todaka.summarloom.http.server;

import static org.junit.jupiter.api.Assertions.*;

import dev.todaka.summarloom.http.server.Http1ConnectionState.Body;
import dev.todaka.summarloom.http.server.Http1ConnectionState.Phase;
import dev.todaka.summarloom.http.server.Http1ConnectionState.Response;
import dev.todaka.summarloom.json.JsonMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Replays traces of specs/http/http1.qnt, which specs/generate-traces.sh creates. */
class Http1ConnectionStateConformanceTest {

    record Trace(List<State> states) {}

    record Variant(String tag) {}

    record State(Variant phase, Variant body, Variant response, boolean keepAlive, boolean draining,
            String event) {}

    private static final Map<Phase, String> PHASES = new EnumMap<>(Map.of(
            Phase.IDLE, "Idle", Phase.HANDLING, "Handling", Phase.CLOSED, "Closed"));
    private static final Map<Body, String> BODIES = new EnumMap<>(Map.of(
            Body.NO_BODY, "NoBody", Body.AWAITING, "Awaiting", Body.UNREAD, "Unread", Body.CONSUMED, "Consumed"));
    private static final Map<Response, String> RESPONSES = new EnumMap<>(Map.of(
            Response.NOT_STARTED, "NotStarted", Response.COMMITTED, "Committed", Response.COMPLETE, "Complete"));

    @Test
    void followsTheSpecification() throws Exception {
        var mapper = new JsonMapper();
        Set<String> events = new HashSet<>();
        boolean reused = false;
        List<Path> files;
        try (var list = Files.list(Path.of(getClass().getResource("/traces/http1").toURI()))) {
            files = list.sorted().toList();
        }
        assertFalse(files.isEmpty());
        for (Path file : files) {
            var states = mapper.readValue(Files.readAllBytes(file), Trace.class).states();
            var actual = new Http1ConnectionState();
            for (int i = 0; i < states.size(); i++) {
                State expected = states.get(i);
                String message = file.getFileName() + ", state " + i + " after " + expected.event();
                boolean reusable = apply(actual, expected);
                assertEquals(expected.phase().tag(), PHASES.get(actual.phase()), message);
                assertEquals(expected.body().tag(), BODIES.get(actual.body()), message);
                assertEquals(expected.response().tag(), RESPONSES.get(actual.response()), message);
                assertEquals(expected.keepAlive(), actual.keepAlive(), message);
                assertEquals(expected.draining(), actual.draining(), message);
                events.add(expected.event());
                reused |= reusable;
            }
        }
        assertEquals(Set.of("init", "receive", "sendContinue", "consumeBody", "commitResponse", "completeResponse",
                "finishExchange", "drain", "abort"), events);
        assertTrue(reused, "No trace reuses a connection");
    }

    /** Returns whether the event was the end of an exchange after which the connection is reused. */
    private static boolean apply(Http1ConnectionState state, State expected) {
        switch (expected.event()) {
            case "init" -> { }
            case "receive" -> {
                Body body = BODIES.entrySet().stream()
                        .filter(e -> e.getValue().equals(expected.body().tag())).findFirst().orElseThrow().getKey();
                assertTrue(state.receive(body, expected.keepAlive()));
            }
            case "sendContinue" -> state.sendContinue();
            case "consumeBody" -> state.consumeBody();
            case "commitResponse" -> state.commitResponse();
            case "completeResponse" -> state.completeResponse();
            case "finishExchange" -> {
                boolean reusable = state.finishExchange();
                assertEquals(expected.phase().tag().equals("Idle"), reusable);
                return reusable;
            }
            case "drain" -> state.drain();
            case "abort" -> state.abort();
            default -> fail("Unknown event " + expected.event());
        }
        return false;
    }

    @Test
    void rejectsTransitionsThatAreNotEnabled() {
        var state = new Http1ConnectionState();
        assertThrows(IllegalStateException.class, state::commitResponse);
        assertThrows(IllegalStateException.class, state::finishExchange);
        state.receive(Body.AWAITING, true);
        assertThrows(IllegalStateException.class, state::consumeBody);
        assertThrows(IllegalStateException.class, () -> state.receive(Body.NO_BODY, true));
        state.commitResponse();
        assertThrows(IllegalStateException.class, state::sendContinue);
        assertThrows(IllegalStateException.class, state::commitResponse);
        state.abort();
        assertFalse(state.receive(Body.NO_BODY, true));
    }
}
