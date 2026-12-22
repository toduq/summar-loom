package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.HttpCookie;
import dev.todaka.summarloom.http.HttpHeaders;
import dev.todaka.summarloom.http.ResponseCookie;
import dev.todaka.summarloom.http.server.HttpServerRequest;
import dev.todaka.summarloom.http.server.HttpServerResponse;
import dev.todaka.summarloom.json.JsonMapper;
import java.time.Duration;
import java.util.List;

/** Finds the session of a request when it is needed, and keeps the cookie of the client up to date. */
final class RequestSession {

    private static final String ATTRIBUTE = RequestSession.class.getName();

    /** What all requests share. */
    record Settings(SessionRepository repository, SessionProperties properties, JsonMapper json) {}

    private final Settings settings;
    private final HttpServerRequest request;
    private final HttpServerResponse response;
    private boolean searched;
    private WebSession session;
    /** The cookie sent with this response, or null. */
    private ResponseCookie cookie;

    RequestSession(Settings settings, HttpServerRequest request, HttpServerResponse response) {
        this.settings = settings;
        this.request = request;
        this.response = response;
        request.setAttribute(ATTRIBUTE, this);
    }

    static RequestSession of(HttpServerRequest request) {
        return (RequestSession) request.getAttribute(ATTRIBUTE);
    }

    WebSession get(boolean create) {
        if (!searched) {
            searched = true;
            session = find();
        }
        if (session != null && session.isEnded()) {
            session = null;
        }
        if (session == null && create) {
            session = WebSession.create(settings.repository, settings.properties.timeout(), settings.json, this::send);
        }
        return session;
    }

    private WebSession find() {
        String name = settings.properties.cookie().name();
        String token = request.getCookies().stream().filter(sent -> sent.name().equals(name))
                .map(HttpCookie::value).findFirst().orElse(null);
        if (token == null) {
            return null;
        }
        var found = WebSession.find(token, settings.repository, settings.properties.timeout(), settings.json, this::send);
        if (found != null && settings.properties.cookie().maxAge() != null && !response.isCommitted()) {
            // Otherwise, the browser would forget the cookie although the session is in use
            send(token);
        }
        return found;
    }

    private void send(String token) {
        if (response.isCommitted()) {
            if (token == null) {
                // The session has ended anyway, so that the cookie has no effect
                return;
            }
            throw new IllegalStateException("The response is already committed, so that it cannot set the session cookie");
        }
        var properties = settings.properties.cookie();
        var builder = ResponseCookie.from(properties.name(), token == null ? "" : token).path("/").httpOnly(true)
                .secure(properties.secure() == null ? request.isSecure() : properties.secure())
                .sameSite(properties.sameSite().value);
        Duration maxAge = token == null ? Duration.ZERO : properties.maxAge();
        cookie = (maxAge == null ? builder : builder.maxAge(maxAge)).build();
        writeCookie();
    }

    /** Adds the cookie to the response, in place of an earlier one. */
    void writeCookie() {
        if (cookie == null) {
            return;
        }
        HttpHeaders headers = response.getHeaders();
        List<String> others = headers.get(HttpHeaders.SET_COOKIE).stream()
                .filter(other -> !other.startsWith(settings.properties.cookie().name() + "=")).toList();
        headers.remove(HttpHeaders.SET_COOKIE);
        others.forEach(other -> headers.add(HttpHeaders.SET_COOKIE, other));
        response.addCookie(cookie);
    }
}
