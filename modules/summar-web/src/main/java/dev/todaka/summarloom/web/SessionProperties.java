package dev.todaka.summarloom.web;

import dev.todaka.summarloom.context.ConfigurationProperties;
import dev.todaka.summarloom.context.DefaultValue;
import java.time.Duration;

/**
 * The settings of sessions.
 *
 * @param timeout how long a session lasts without requests
 * @param maxSessions how many sessions are kept in memory at once
 */
@ConfigurationProperties("server.session")
public record SessionProperties(
        @DefaultValue("30m") Duration timeout,
        @DefaultValue("100000") int maxSessions,
        Cookie cookie) {

    public SessionProperties {
        if (timeout.compareTo(Duration.ofSeconds(1)) < 0 || timeout.compareTo(Duration.ofDays(3650)) > 0) {
            throw new IllegalArgumentException("server.session.timeout must be between a second and ten years");
        }
        cookie = cookie == null ? new Cookie("SESSION", null, SameSite.LAX, null) : cookie;
    }

    /** Which requests from other sites include the cookie. */
    public enum SameSite {
        STRICT("Strict"), LAX("Lax"), NONE("None");

        final String value;

        SameSite(String value) {
            this.value = value;
        }
    }

    /**
     * @param secure whether browsers send the cookie over TLS only. By default, this is the case if the
     *     request that creates the session uses TLS. Set it if a proxy in front of the server does that
     * @param maxAge how long browsers keep the cookie after the last request. By default, until they are closed
     */
    public record Cookie(
            @DefaultValue("SESSION") String name,
            Boolean secure,
            @DefaultValue("lax") SameSite sameSite,
            Duration maxAge) {
    }
}
