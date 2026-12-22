package dev.todaka.summarloom.web;

import dev.todaka.summarloom.context.ConfigurationProperties;
import dev.todaka.summarloom.context.DefaultValue;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;

/**
 * The settings of the protection against requests forged by other sites.
 *
 * @param enabled whether such requests are rejected
 * @param trustedOrigins the origins of other sites that may send requests, such as {@code https://app.example.com}
 */
@ConfigurationProperties("server.csrf")
public record CsrfProperties(@DefaultValue("true") boolean enabled, List<String> trustedOrigins) {

    public CsrfProperties {
        trustedOrigins = trustedOrigins == null ? List.of() : List.copyOf(trustedOrigins);
        trustedOrigins.forEach(CsrfProperties::validate);
    }

    /** Requires the form that browsers send, because a typing error would otherwise remain unnoticed. */
    private static void validate(String origin) {
        try {
            var uri = new URI(origin);
            boolean defaultPort = "http".equals(uri.getScheme()) && uri.getPort() == 80
                    || "https".equals(uri.getScheme()) && uri.getPort() == 443;
            if (uri.getHost() != null && !defaultPort && origin.equals(origin.toLowerCase(java.util.Locale.ROOT))
                    && origin.equals(uri.getScheme() + "://" + uri.getHost()
                            + (uri.getPort() < 0 ? "" : ":" + uri.getPort()))) {
                return;
            }
        } catch (URISyntaxException _) {
            // Reported below
        }
        throw new IllegalArgumentException("Not an origin such as https://app.example.com: " + origin);
    }
}
