package dev.todaka.summarloom.web;

import static org.junit.jupiter.api.Assertions.*;

import dev.todaka.summarloom.json.JsonMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Replays traces of specs/web/session.qnt, which specs/generate-traces.sh creates. */
class WebSessionConformanceTest {

    private static final Duration TIMEOUT = Duration.ofHours(1);

    private final JsonMapper json = new JsonMapper();
    private MemorySessionRepository repository;
    /** The cookies for the keys of the model. */
    private final Map<Integer, String> tokens = new HashMap<>();
    private final Map<Integer, String> keys = new HashMap<>();
    private final Map<Integer, WebSession> requests = new HashMap<>();
    /** Sessions that a request has taken out of the repository. */
    private final Map<Integer, Map<String, String>> detached = new HashMap<>();
    private String lastToken;

    @SuppressWarnings("unchecked") // The format of the traces is fixed
    private static <T> T get(Map<?, ?> map, String key) {
        return (T) map.get(key);
    }

    private static int number(Map<?, ?> state, String key) {
        return Integer.parseInt(get(get(state, key), "#bigint"));
    }

    @Test
    void followsTheSpecification() throws Exception {
        Set<String> events = new HashSet<>();
        List<Path> files;
        try (var list = Files.list(Path.of(getClass().getResource("/traces/session").toURI()))) {
            files = list.sorted().toList();
        }
        assertFalse(files.isEmpty());
        for (Path file : files) {
            repository = new MemorySessionRepository(100, System::nanoTime);
            List.of(tokens, keys, requests, detached).forEach(Map::clear);
            List<Map<?, ?>> states = get(json.readValue(Files.readAllBytes(file), Map.class), "states");
            for (int i = 0; i < states.size(); i++) {
                Map<?, ?> state = states.get(i);
                String event = get(state, "event");
                boolean flag = WebSessionConformanceTest.<Boolean>get(state, "eventFlag");
                String message = file.getFileName() + ", state " + i + " after " + event;
                apply(event, number(state, "eventRequest"), number(state, "eventKey"), flag, message);
                compare(state, message);
                events.add(event + (event.equals("attach") || flag ? "" : " refused"));
            }
        }
        assertEquals(Set.of("init refused", "create", "find", "find refused", "login", "login refused", "logout",
                "logout refused", "detach", "detach refused", "attach", "invalidate", "invalidate refused", "expire",
                "finish"), events);
    }

    private void apply(String event, int request, int key, boolean flag, String message) {
        WebSession session = requests.get(request);
        switch (event) {
            case "init" -> { }
            case "create" -> {
                requests.put(request, WebSession.create(repository, TIMEOUT, json, token -> lastToken = token));
                learn(request, key);
            }
            case "find" -> {
                var found = WebSession.find(tokens.get(key), repository, TIMEOUT, json, token -> lastToken = token);
                assertEquals(flag, found != null, message);
                if (flag) {
                    requests.put(request, found);
                }
            }
            case "login" -> attempt(flag, () -> session.setAttribute("user", "alice"), message);
            case "logout" -> attempt(flag, () -> session.removeAttribute("user"), message);
            case "detach" -> {
                if (session.isEnded()) {
                    // It has already noticed that the session is gone. The model allows it to try again
                    assertFalse(flag, message);
                } else {
                    attempt(flag, () -> detached.put(request, session.detach()), message);
                }
            }
            case "attach" -> {
                session.attach(detached.remove(request));
                assertEquals(flag ? "alice" : null, session.getAttribute("user", String.class), message);
                learn(request, key);
            }
            case "invalidate" -> {
                if (!session.isEnded()) {
                    session.invalidate();
                    assertNull(lastToken, "Deletes the cookie");
                }
                requests.remove(request);
            }
            case "expire" -> repository.delete(keys.get(key));
            case "finish" -> {
                requests.remove(request);
                detached.remove(request);
            }
            default -> fail("Unknown event " + event);
        }
    }

    private void learn(int request, int key) {
        tokens.put(key, lastToken);
        assertNull(keys.put(key, requests.get(request).getId()));
        assertNotEquals(lastToken, keys.get(key), "The key does not reveal the cookie");
    }

    private static void attempt(boolean succeeds, Runnable action, String message) {
        if (succeeds) {
            action.run();
        } else {
            assertThrows(IllegalStateException.class, action::run, message);
        }
    }

    private void compare(Map<?, ?> state, String message) {
        int live = 0;
        for (List<Map<?, ?>> entry : WebSessionConformanceTest.<List<List<Map<?, ?>>>>get(get(state, "store"), "#map")) {
            int key = Integer.parseInt(get(entry.get(0), "#bigint"));
            var stored = keys.containsKey(key) ? repository.find(keys.get(key), TIMEOUT) : java.util.Optional.empty();
            Object expected = null;
            if (entry.get(1).get("tag").equals("Live")) {
                live++;
                expected = Boolean.TRUE.equals(entry.get(1).get("value")) ? Map.of("user", "\"alice\"") : Map.of();
            }
            assertEquals(expected, stored.orElse(null), message + ", key " + key);
        }
        assertEquals(live, repository.size(), message);
    }
}
