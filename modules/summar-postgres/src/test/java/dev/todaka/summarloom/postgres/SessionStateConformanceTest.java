package dev.todaka.summarloom.postgres;

import static org.junit.jupiter.api.Assertions.*;

import dev.todaka.summarloom.json.JsonMapper;
import dev.todaka.summarloom.postgres.SessionState.Phase;
import dev.todaka.summarloom.postgres.SessionState.TlsMode;
import dev.todaka.summarloom.postgres.SessionState.Transaction;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Replays traces of specs/postgres/session.qnt, which specs/generate-traces.sh creates. */
class SessionStateConformanceTest {

    record Trace(List<State> states) {}

    record Variant(String tag) {}

    record State(Variant tlsMode, Variant phase, boolean tls, Variant transaction, String event, boolean eventFlag,
            Variant eventTransaction) {}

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
            var actual = new SessionState(TlsMode.valueOf(upper(states.getFirst().tlsMode())));
            for (int i = 0; i < states.size(); i++) {
                State expected = states.get(i);
                String message = file.getFileName() + ", state " + i + " after " + expected.event();
                apply(actual, expected, message);
                assertEquals(upper(expected.phase()), actual.phase().name(), message);
                assertEquals(expected.tls(), actual.isTls(), message);
                assertEquals(upper(expected.transaction()), actual.transaction().name(), message);
                events.add(expected.event());
            }
        }
        assertEquals(Set.of("init", "tlsAnswer", "tlsEstablished", "passwordRequested", "scramStarted",
                "scramVerified", "accepted", "send", "rows", "completed", "ready", "giveBack", "abort"), events);
    }

    private static String upper(Variant variant) {
        return variant.tag().toUpperCase(Locale.ROOT);
    }

    private static void apply(SessionState state, State expected, String message) {
        boolean flag = expected.eventFlag();
        switch (expected.event()) {
            case "init" -> { }
            case "tlsAnswer" -> assertEquals(!expected.phase().tag().equals("Closed"), state.tlsAnswer(flag), message);
            case "tlsEstablished" -> state.tlsEstablished();
            case "passwordRequested" -> assertEquals(flag, state.passwordRequested(), message);
            case "scramStarted" -> state.scramStarted();
            case "scramVerified" -> state.scramVerified();
            case "accepted" -> assertEquals(flag, state.accepted(), message);
            case "send" -> state.send(flag);
            case "rows" -> state.rows();
            case "completed" -> state.completed();
            case "ready" -> state.ready(Transaction.valueOf(upper(expected.eventTransaction())));
            case "giveBack" -> {
                assertEquals(flag, state.isReusable(), message);
                if (!flag) {
                    state.abort();
                }
            }
            case "abort" -> state.abort();
            default -> fail("Unknown event " + expected.event());
        }
    }

    @Test
    void rejectsTransitionsThatAreNotEnabled() {
        var state = new SessionState(TlsMode.REQUIRED);
        assertThrows(IllegalStateException.class, state::accepted);
        assertTrue(state.tlsAnswer(true));
        assertThrows(IllegalStateException.class, state::scramStarted);
        state.tlsEstablished();
        assertThrows(IllegalStateException.class, state::scramVerified);
        state.scramStarted();
        state.scramVerified();
        assertThrows(IllegalStateException.class, state::scramVerified);
        assertTrue(state.accepted());
        assertThrows(IllegalStateException.class, () -> state.send(false));
        state.ready(Transaction.IDLE);
        assertThrows(IllegalStateException.class, () -> state.send(true));
        state.send(false);
        assertThrows(IllegalStateException.class, () -> state.ready(Transaction.IDLE));
        state.completed();
        state.ready(Transaction.FAILED);
        assertThrows(IllegalStateException.class, () -> state.send(true));
        assertFalse(state.isReusable());
        assertEquals(Phase.READY, state.abort());
        assertThrows(IllegalStateException.class, () -> state.send(false));
    }
}
