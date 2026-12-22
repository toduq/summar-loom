package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.HttpMethod;
import dev.todaka.summarloom.http.MediaType;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Selects the controller method for a request. */
final class RouteTable {

    record Match(Route route, Map<String, String> variables) {}

    private final List<Route> routes;

    RouteTable(List<Route> routes) {
        var sorted = new ArrayList<>(routes);
        sorted.sort(Comparator.comparing(Route::pattern));
        for (int i = 0; i < sorted.size(); i++) {
            for (int j = i + 1; j < sorted.size(); j++) {
                if (sorted.get(i).isAmbiguousWith(sorted.get(j))) {
                    throw new IllegalStateException("Ambiguous mapping: " + sorted.get(i) + " and " + sorted.get(j));
                }
            }
        }
        this.routes = List.copyOf(sorted);
    }

    /**
     * Returns the best match.
     *
     * @param accepted the types of the Accept header, in the order of preference
     * @throws RequestException if no route matches; the status tells which condition was not met
     */
    Match match(HttpMethod method, List<String> path, MediaType contentType, List<MediaType> accepted) {
        var matches = new ArrayList<Match>();
        for (Route route : routes) {
            Map<String, String> variables = route.pattern().match(path);
            if (variables != null) {
                matches.add(new Match(route, variables));
            }
        }
        if (matches.isEmpty()) {
            throw new NoResourceFoundException();
        }
        Set<HttpMethod> allowed = allowedMethods(matches);
        matches.removeIf(match -> !match.route.acceptsMethod(method));
        if (matches.isEmpty()) {
            throw new HttpRequestMethodNotSupportedException(format(allowed));
        }
        matches.removeIf(match -> !match.route.consumes(contentType));
        if (matches.isEmpty()) {
            throw new HttpMediaTypeNotSupportedException();
        }
        matches.removeIf(match -> !match.route.produces(accepted));
        if (matches.isEmpty()) {
            throw new HttpMediaTypeNotAcceptableException();
        }
        return matches.stream().min(Comparator
                .comparing((Match match) -> match.route.pattern())
                .thenComparing(match -> match.route.consumes().isEmpty())
                .thenComparing(match -> match.route.preference(accepted))
                .thenComparing(match -> !match.route.methods().contains(method))).orElseThrow();
    }

    private static Set<HttpMethod> allowedMethods(List<Match> matches) {
        Set<HttpMethod> allowed = EnumSet.of(HttpMethod.OPTIONS);
        for (Match match : matches) {
            allowed.addAll(match.route.methods().isEmpty()
                    ? EnumSet.allOf(HttpMethod.class) : match.route.methods());
        }
        if (allowed.contains(HttpMethod.GET)) {
            allowed.add(HttpMethod.HEAD);
        }
        return allowed;
    }

    private static String format(Set<HttpMethod> methods) {
        return methods.stream().map(HttpMethod::name).collect(Collectors.joining(", "));
    }
}
