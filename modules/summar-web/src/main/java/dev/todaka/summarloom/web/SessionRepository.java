package dev.todaka.summarloom.web;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;

/**
 * Stores the attributes of sessions. By default, they are kept in the memory of the application.
 * Declare a bean of this type to store them elsewhere, so that they survive a restart or are shared
 * by several servers.
 *
 * <p>Each method must be atomic, because requests of the same client run at the same time. Keys are
 * hashes of the cookies: reading them does not allow anyone to take over a session.
 */
public interface SessionRepository {

    /** Stores a new session that ends if it is not used until the timeout has passed. */
    void create(String key, Map<String, String> attributes, Duration timeout);

    /** Returns the attributes and lets the timeout start again. Returns nothing if the session has ended. */
    Optional<Map<String, String>> find(String key, Duration timeout);

    /**
     * Changes an attribute, or removes it if the value is null. Returns false if the session has
     * ended, and must not create it again in this case.
     */
    boolean update(String key, String name, String value);

    /** Ends the session and returns its last attributes. Returns nothing if it has already ended. */
    Optional<Map<String, String>> delete(String key);
}
