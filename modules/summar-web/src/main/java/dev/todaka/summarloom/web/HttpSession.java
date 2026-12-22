package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.server.HttpServerRequest;
import java.util.Set;

/**
 * Data of one client that lasts for several requests. Controller methods can take it as a parameter,
 * which creates a session if there is none, before the method runs. To create one only after a
 * successful login, use {@link #getSession} instead.
 *
 * <p>Attributes are stored as JSON, wherever the sessions are kept. {@link #getAttribute} therefore
 * needs the type and returns a new object each time; changing that object has no effect until it is
 * passed to {@link #setAttribute}. Changes are stored immediately, even if the request fails later.
 * A request does not see changes that others make while it is running.
 *
 * <p>Only valid until the request has been handled.
 */
public interface HttpSession {

    /** Returns the session of the request. Creates one if there is none. */
    static HttpSession getSession(HttpServerRequest request) {
        return getSession(request, true);
    }

    /** Returns the session of the request. If there is none, creates one or returns null. */
    static HttpSession getSession(HttpServerRequest request, boolean create) {
        return RequestSession.of(request).get(create);
    }

    /** Identifies the session in the {@link SessionRepository}. Differs from the cookie, so that it can be logged. */
    String getId();

    /** Returns the attribute, or null if it is absent. */
    <T> T getAttribute(String name, Class<T> type);

    /**
     * Stores the attribute as JSON, or removes it if the value is null.
     *
     * @throws IllegalStateException if the session has ended in the meantime
     */
    void setAttribute(String name, Object value);

    /** @throws IllegalStateException if the session has ended in the meantime */
    void removeAttribute(String name);

    Set<String> getAttributeNames();

    /**
     * Replaces the cookie and the ID, and keeps the attributes. Call this whenever a user logs in:
     * otherwise, someone who knew the cookie before the login would be logged in as well.
     *
     * @throws IllegalStateException if the session has ended in the meantime, or if the response is
     *     already committed. In both cases, there is no session any more
     */
    void changeSessionId();

    /** Ends the session and deletes the cookie. */
    void invalidate();
}
