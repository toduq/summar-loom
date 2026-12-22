package dev.todaka.summarloom.web;

import java.util.ArrayList;
import java.util.List;

/** Collects the interceptors. They are applied in the sequence of their registration. */
public final class InterceptorRegistry {

    private final List<Registration> registrations = new ArrayList<>();

    InterceptorRegistry() {}

    /** Adds an interceptor for all paths. The result allows to narrow them down. */
    public Registration addInterceptor(HandlerInterceptor interceptor) {
        var registration = new Registration(interceptor);
        registrations.add(registration);
        return registration;
    }

    List<HandlerInterceptor> matching(List<String> path) {
        return registrations.stream().filter(r -> r.matches(path)).map(r -> r.interceptor).toList();
    }

    public static final class Registration {

        private final HandlerInterceptor interceptor;
        private final List<PathPattern> included = new ArrayList<>();
        private final List<PathPattern> excluded = new ArrayList<>();

        private Registration(HandlerInterceptor interceptor) {
            this.interceptor = interceptor;
        }

        /** Restricts the interceptor to paths such as {@code "/api/**"}. */
        public Registration addPathPatterns(String... patterns) {
            for (String pattern : patterns) {
                included.add(PathPattern.parse(pattern));
            }
            return this;
        }

        public Registration excludePathPatterns(String... patterns) {
            for (String pattern : patterns) {
                excluded.add(PathPattern.parse(pattern));
            }
            return this;
        }

        private boolean matches(List<String> path) {
            return (included.isEmpty() || included.stream().anyMatch(pattern -> pattern.match(path) != null))
                    && excluded.stream().noneMatch(pattern -> pattern.match(path) != null);
        }
    }
}
