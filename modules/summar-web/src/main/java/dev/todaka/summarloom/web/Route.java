package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.HttpMethod;
import dev.todaka.summarloom.http.MediaType;
import java.util.List;
import java.util.Set;

/**
 * A controller method with the conditions under which it is called. Empty collections mean that
 * there is no condition.
 */
record Route(PathPattern pattern, Set<HttpMethod> methods, List<MediaType> consumes, List<MediaType> produces,
        InvocableMethod handler) {

    boolean acceptsMethod(HttpMethod method) {
        return methods.isEmpty() || methods.contains(method)
                || method == HttpMethod.HEAD && methods.contains(HttpMethod.GET);
    }

    boolean consumes(MediaType type) {
        return consumes.isEmpty() || type != null && consumes.stream().anyMatch(accepted -> accepted.includes(type));
    }

    boolean produces(List<MediaType> accepted) {
        return produces.isEmpty() || preference(accepted) < Integer.MAX_VALUE;
    }

    /** Returns the position of the first accepted type that this route can produce. */
    int preference(List<MediaType> accepted) {
        for (int i = 0; i < accepted.size(); i++) {
            MediaType type = accepted.get(i);
            if (produces.stream().anyMatch(type::isCompatibleWith)) {
                return i;
            }
        }
        return Integer.MAX_VALUE;
    }

    /** Tells whether some request would match both routes equally well. */
    boolean isAmbiguousWith(Route other) {
        return pattern.equals(other.pattern) && methods.equals(other.methods)
                && consumes.equals(other.consumes) && produces.equals(other.produces);
    }

    @Override
    public String toString() {
        return methods + " " + pattern + " -> " + handler;
    }
}
