package dev.todaka.summarloom.mysql;

import static org.junit.jupiter.api.Assertions.*;

import dev.todaka.summarloom.json.JsonMapper;
import dev.todaka.summarloom.mysql.SessionState.Phase;
import dev.todaka.summarloom.mysql.SessionState.TlsMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Replays traces of specs/mysql/session.qnt, which specs/generate-traces.sh creates. */
class SessionStateConformanceTest {

    record Trace(List<State> states) {}

    record Variant(String tag) {}

    record State(Variant tlsMode, Variant phase, boolean tls, boolean inTransaction, String event, boolean eventFlag) {}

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
            var actual = new SessionState(TlsMode.valueOf(states.getFirst().tlsMode().tag().toUpperCase(Locale.ROOT)));
            for (int i = 0; i < states.size(); i++) {
                State expected = states.get(i);
                String message = file.getFileName() + ", state " + i + " after " + expected.event();
                apply(actual, expected, message);
                assertEquals(expected.phase().tag().toUpperCase(Locale.ROOT), actual.phase().name(), message);
                assertEquals(expected.tls(), actual.isTls(), message);
                assertEquals(expected.inTransaction(), actual.isInTransaction(), message);
                events.add(expected.event());
            }
        }
        assertEquals(Set.of("init", "greeting", "tlsEstablished", "passwordRequested", "authenticated", "send", "ok",
                "error", "prepared", "resultSet", "columnsRead", "giveBack", "abort"), events);
    }

    private static void apply(SessionState state, State expected, String message) {
        boolean flag = expected.eventFlag();
        switch (expected.event()) {
            case "init" -> { }
            case "greeting" -> assertEquals(!expected.phase().tag().equals("Closed"), state.greeting(flag), message);
            case "tlsEstablished" -> state.tlsEstablished();
            case "passwordRequested" -> assertEquals(flag, state.passwordRequested(), message);
            case "authenticated" -> state.authenticated();
            case "send" -> state.send();
            case "ok" -> state.ok(flag);
            case "error" -> state.error();
            case "prepared" -> state.prepared();
            case "resultSet" -> state.resultSet();
            case "columnsRead" -> state.columnsRead();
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
        assertThrows(IllegalStateException.class, state::authenticated);
        assertTrue(state.greeting(true));
        assertThrows(IllegalStateException.class, state::authenticated);
        state.tlsEstablished();
        assertThrows(IllegalStateException.class, state::send);
        state.authenticated();
        state.send();
        assertThrows(IllegalStateException.class, state::send);
        assertThrows(IllegalStateException.class, state::columnsRead);
        assertFalse(state.isReusable());
        assertEquals(Phase.AWAITING, state.abort());
        assertThrows(IllegalStateException.class, () -> state.ok(false));
    }
}
