package dev.todaka.summarloom.web;

import dev.todaka.summarloom.context.Annotations;
import dev.todaka.summarloom.context.ApplicationContext;
import dev.todaka.summarloom.context.Order;
import dev.todaka.summarloom.http.HttpMethod;
import dev.todaka.summarloom.http.MediaType;
import dev.todaka.summarloom.http.ResponseEntity;
import dev.todaka.summarloom.json.JsonMapper;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

/** Collects the annotated methods of all controllers and advices. */
final class ControllerMappings {

    /** The attributes shared by {@link RequestMapping} and its shortcuts. */
    private record Mapping(List<String> paths, Set<HttpMethod> methods, List<MediaType> consumes,
            List<MediaType> produces) {

        static final Mapping NONE = new Mapping(List.of(""), Set.of(), List.of(), List.of());

        static Mapping of(String[] value, String[] path, String[] consumes, String[] produces,
                HttpMethod... methods) {
            var paths = Stream.of(value, path).flatMap(Stream::of).distinct().toList();
            return new Mapping(paths.isEmpty() ? List.of("") : paths, Set.of(methods),
                    parseTypes(consumes), parseTypes(produces));
        }

        private static List<MediaType> parseTypes(String[] types) {
            return Stream.of(types).map(MediaType::parseMediaType).toList();
        }
    }

    private final JsonMapper json;
    private final List<HandlerMethodArgumentResolver> resolvers;
    private final RouteTable routes;
    /** The exception handlers of each controller class, and those that apply to all. */
    private final Map<Class<?>, Map<Class<?>, InvocableMethod>> localHandlers = new HashMap<>();
    private final List<Map<Class<?>, InvocableMethod>> globalHandlers = new ArrayList<>();

    ControllerMappings(ApplicationContext context, JsonMapper json, List<HandlerMethodArgumentResolver> resolvers) {
        this.json = json;
        this.resolvers = resolvers;
        var found = new ArrayList<Route>();
        for (String name : context.getBeanNamesForAnnotation(Controller.class)) {
            addController(context.getType(name), context.getBean(name, Object.class), found);
        }
        this.routes = new RouteTable(found);
        context.getBeanNamesForAnnotation(ControllerAdvice.class).stream()
                .sorted(Comparator.comparingInt(name -> order(context.getType(name))))
                .forEach(name -> globalHandlers.add(
                        exceptionHandlers(context.getType(name), context.getBean(name, Object.class))));
    }

    private static int order(Class<?> type) {
        var order = Annotations.find(type, Order.class);
        return order == null ? Integer.MAX_VALUE : order.value();
    }

    RouteTable routes() {
        return routes;
    }

    private void addController(Class<?> type, Object bean, List<Route> found) {
        Mapping shared = mapping(type.getAnnotation(RequestMapping.class));
        for (Method method : methods(type)) {
            Mapping mapping = mapping(method);
            if (mapping == null) {
                continue;
            }
            checkReturnType(type, method);
            var handler = new InvocableMethod(bean, method, json, resolvers, false);
            var methods = mapping.methods.isEmpty() ? shared.methods : mapping.methods;
            var consumes = mapping.consumes.isEmpty() ? shared.consumes : mapping.consumes;
            var produces = mapping.produces.isEmpty() ? shared.produces : mapping.produces;
            for (String prefix : shared.paths) {
                for (String path : mapping.paths) {
                    found.add(new Route(PathPattern.parse(PathPattern.join(prefix, path)), methods, consumes,
                            produces, handler));
                }
            }
        }
        localHandlers.put(type, exceptionHandlers(type, bean));
    }

    /** Returns the methods of the class and its superclasses, without those that are overridden. */
    private static List<Method> methods(Class<?> type) {
        Map<List<Object>, Method> methods = new LinkedHashMap<>();
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Method method : c.getDeclaredMethods()) {
                if (!method.isSynthetic() && !Modifier.isStatic(method.getModifiers())) {
                    methods.putIfAbsent(List.of(method.getName(), List.of(method.getParameterTypes())), method);
                }
            }
        }
        return List.copyOf(methods.values());
    }

    private static Mapping mapping(RequestMapping mapping) {
        return mapping == null ? Mapping.NONE
                : Mapping.of(mapping.value(), mapping.path(), mapping.consumes(), mapping.produces(), mapping.method());
    }

    private static Mapping mapping(Method method) {
        for (var annotation : method.getAnnotations()) {
            Mapping mapping = switch (annotation) {
                case RequestMapping m -> mapping(m);
                case GetMapping m -> Mapping.of(m.value(), m.path(), m.consumes(), m.produces(), HttpMethod.GET);
                case PostMapping m -> Mapping.of(m.value(), m.path(), m.consumes(), m.produces(), HttpMethod.POST);
                case PutMapping m -> Mapping.of(m.value(), m.path(), m.consumes(), m.produces(), HttpMethod.PUT);
                case PatchMapping m -> Mapping.of(m.value(), m.path(), m.consumes(), m.produces(), HttpMethod.PATCH);
                case DeleteMapping m -> Mapping.of(m.value(), m.path(), m.consumes(), m.produces(), HttpMethod.DELETE);
                default -> null;
            };
            if (mapping != null) {
                return mapping;
            }
        }
        return null;
    }

    private static void checkReturnType(Class<?> type, Method method) {
        Class<?> returned = method.getReturnType();
        boolean supported = returned == void.class || returned == ResponseEntity.class
                || StreamingResponseBody.class.isAssignableFrom(returned)
                || Annotations.isPresent(type, ResponseBody.class) || method.isAnnotationPresent(ResponseBody.class);
        if (!supported) {
            throw new IllegalStateException(method + " would have to render a view, which is not supported. "
                    + "Use @RestController or @ResponseBody to return the response body");
        }
    }

    private Map<Class<?>, InvocableMethod> exceptionHandlers(Class<?> type, Object bean) {
        var handlers = new HashMap<Class<?>, InvocableMethod>();
        for (Method method : methods(type)) {
            var annotation = method.getAnnotation(ExceptionHandler.class);
            if (annotation == null) {
                continue;
            }
            checkReturnType(type, method);
            var handler = new InvocableMethod(bean, method, json, resolvers, true);
            List<Class<?>> exceptions = new ArrayList<>(List.of(annotation.value()));
            if (exceptions.isEmpty()) {
                Stream.of(method.getParameterTypes()).filter(Throwable.class::isAssignableFrom).forEach(exceptions::add);
            }
            if (exceptions.isEmpty()) {
                throw new IllegalStateException(method + " does not declare which exceptions it handles");
            }
            for (Class<?> exception : exceptions) {
                InvocableMethod existing = handlers.put(exception, handler);
                if (existing != null) {
                    throw new IllegalStateException("Both " + existing + " and " + handler + " handle "
                            + exception.getName());
                }
            }
        }
        return handlers;
    }

    record ExceptionMatch(InvocableMethod handler, Throwable exception) {}

    /**
     * Finds the handler for an exception or for one of its causes. The controller that failed takes
     * precedence, and may be null if the exception was thrown before one was selected.
     */
    ExceptionMatch findExceptionHandler(HandlerMethod controller, Throwable exception) {
        if (controller != null) {
            for (var entry : localHandlers.entrySet()) {
                // The class of the bean may be a generated subclass
                if (entry.getKey().isInstance(controller.bean())) {
                    ExceptionMatch match = find(entry.getValue(), exception);
                    if (match != null) {
                        return match;
                    }
                }
            }
        }
        for (var handlers : globalHandlers) {
            ExceptionMatch match = find(handlers, exception);
            if (match != null) {
                return match;
            }
        }
        return null;
    }

    private static ExceptionMatch find(Map<Class<?>, InvocableMethod> handlers, Throwable exception) {
        int depth = 0;
        for (Throwable e = exception; e != null && depth < 10; e = e.getCause(), depth++) {
            for (Class<?> type = e.getClass(); type != Object.class; type = type.getSuperclass()) {
                InvocableMethod handler = handlers.get(type);
                if (handler != null) {
                    return new ExceptionMatch(handler, e);
                }
            }
        }
        return null;
    }
}
