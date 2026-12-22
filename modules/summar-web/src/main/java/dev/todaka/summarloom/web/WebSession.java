package dev.todaka.summarloom.web;

import dev.todaka.summarloom.json.JsonMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * The session as seen by one request. Specified in specs/web/session.qnt.
 *
 * <p>The attributes read here can be outdated. What is stored is therefore never derived from them.
 */
final class WebSession implements HttpSession {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder BASE64 = Base64.getUrlEncoder().withoutPadding();

    private final SessionRepository repository;
    private final Duration timeout;
    private final JsonMapper json;
    /** Receives the token for the cookie, or null to delete it. */
    private final Consumer<String> cookie;
    private final Map<String, String> attributes = new HashMap<>();
    /** Null while the session is not stored. */
    private String key;

    private WebSession(SessionRepository repository, Duration timeout, JsonMapper json, Consumer<String> cookie) {
        this.repository = repository;
        this.timeout = timeout;
        this.json = json;
        this.cookie = cookie;
    }

    static WebSession create(SessionRepository repository, Duration timeout, JsonMapper json,
            Consumer<String> cookie) {
        var session = new WebSession(repository, timeout, json, cookie);
        session.attach(Map.of());
        return session;
    }

    /** Returns null if the token belongs to no session. */
    static WebSession find(String token, SessionRepository repository, Duration timeout, JsonMapper json,
            Consumer<String> cookie) {
        String key = hash(token);
        var stored = repository.find(key, timeout);
        if (stored.isEmpty()) {
            return null;
        }
        var session = new WebSession(repository, timeout, json, cookie);
        session.key = key;
        session.attributes.putAll(stored.get());
        return session;
    }

    private static String hash(String token) {
        try {
            return BASE64.encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    boolean isEnded() {
        return key == null;
    }

    private String key() {
        if (key == null) {
            throw ended();
        }
        return key;
    }

    private static IllegalStateException ended() {
        return new IllegalStateException("The session has ended");
    }

    @Override
    public String getId() {
        return key();
    }

    @Override
    public <T> T getAttribute(String name, Class<T> type) {
        key();
        String value = attributes.get(name);
        return value == null ? null : json.readValue(value, type);
    }

    @Override
    public void setAttribute(String name, Object value) {
        update(name, value == null ? null : json.writeValueAsString(value));
    }

    @Override
    public void removeAttribute(String name) {
        update(name, null);
    }

    private void update(String name, String value) {
        if (!repository.update(key(), name, value)) {
            throw ended();
        }
        if (value == null) {
            attributes.remove(name);
        } else {
            attributes.put(name, value);
        }
    }

    @Override
    public Set<String> getAttributeNames() {
        key();
        return Set.copyOf(attributes.keySet());
    }

    @Override
    public void changeSessionId() {
        attach(detach());
    }

    /** Takes the session out of the repository. Fails if another request has ended it. */
    Map<String, String> detach() {
        var stored = repository.delete(key());
        key = null;
        return stored.orElseThrow(WebSession::ended);
    }

    /** Stores the session under a new key. */
    void attach(Map<String, String> stored) {
        var bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = BASE64.encodeToString(bytes);
        // Before storing the session, because it fails if the response is already committed
        cookie.accept(token);
        repository.create(hash(token), stored, timeout);
        key = hash(token);
        attributes.clear();
        attributes.putAll(stored);
    }

    @Override
    public void invalidate() {
        repository.delete(key());
        key = null;
        attributes.clear();
        cookie.accept(null);
    }
}
