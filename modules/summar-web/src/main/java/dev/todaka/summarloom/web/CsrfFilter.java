package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.HttpHeaders;
import dev.todaka.summarloom.http.HttpStatus;
import dev.todaka.summarloom.http.server.HttpServerRequest;
import dev.todaka.summarloom.http.server.HttpServerResponse;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Rejects requests that change something and that a browser sends on behalf of another site. Relies
 * on headers that browsers set and that sites cannot change, so that no tokens are needed.
 *
 * <p>Clients other than browsers send neither header. Their requests are accepted, because nobody
 * else can make them send the credentials of their user.
 */
final class CsrfFilter implements Filter {

    private final Set<String> trustedOrigins;

    CsrfFilter(List<String> trustedOrigins) {
        this.trustedOrigins = Set.copyOf(trustedOrigins);
    }

    @Override
    public void doFilter(HttpServerRequest request, HttpServerResponse response, FilterChain chain) throws Exception {
        if (!isAllowed(request)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Request from another site");
        }
        chain.doFilter(request, response);
    }

    private boolean isAllowed(HttpServerRequest request) {
        switch (request.getMethod()) {
            case GET, HEAD, OPTIONS, TRACE -> {
                return true;
            }
            default -> { }
        }
        HttpHeaders headers = request.getHeaders();
        List<String> origins = headers.get(HttpHeaders.ORIGIN);
        if (origins.size() == 1 && trustedOrigins.contains(origins.getFirst())) {
            return true;
        }
        List<String> sites = headers.get("Sec-Fetch-Site");
        if (!sites.isEmpty()) {
            // "none" means that the user started the request, not a site. Subdomains are not trusted
            return sites.stream().allMatch(site -> site.equals("same-origin") || site.equals("none"));
        }
        // Browsers from before 2023, and those that do not trust the connection because it lacks TLS
        String host = request.getHeader(HttpHeaders.HOST);
        return origins.stream().allMatch(origin -> isSameHost(origin, host));
    }

    /** The scheme is not compared, because a proxy may handle TLS. */
    private static boolean isSameHost(String origin, String host) {
        int end = origin.indexOf("://");
        return end > 0 && host != null
                && origin.substring(end + 3).toLowerCase(Locale.ROOT).equals(host.toLowerCase(Locale.ROOT));
    }
}
