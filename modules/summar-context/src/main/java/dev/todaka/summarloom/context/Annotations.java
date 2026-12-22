package dev.todaka.summarloom.context;

import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Finds annotations, including those that are present on other annotations. */
public final class Annotations {

    private Annotations() {}

    /** Returns the annotation that is present on the element or on one of its annotations, or null. */
    public static <A extends Annotation> A find(AnnotatedElement element, Class<A> type) {
        return find(element, type, new HashSet<>());
    }

    private static <A extends Annotation> A find(AnnotatedElement element, Class<A> type, Set<Class<?>> visited) {
        A direct = element.getAnnotation(type);
        if (direct != null) {
            return direct;
        }
        for (Annotation annotation : element.getAnnotations()) {
            Class<? extends Annotation> annotationType = annotation.annotationType();
            if (!annotationType.getName().startsWith("java.") && visited.add(annotationType)) {
                A found = find(annotationType, type, visited);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    public static boolean isPresent(AnnotatedElement element, Class<? extends Annotation> type) {
        return find(element, type) != null;
    }

    /**
     * Returns the methods of a class and its superclasses, those of superclasses first. Overridden
     * methods are left out, private ones are included.
     */
    static List<Method> methods(Class<?> type) {
        var hierarchy = new ArrayList<Class<?>>();
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            hierarchy.addFirst(c);
        }
        Map<Object, Method> methods = new LinkedHashMap<>();
        for (Class<?> c : hierarchy) {
            for (Method method : c.getDeclaredMethods()) {
                if (method.isSynthetic()) {
                    continue;
                }
                var signature = new ArrayList<Object>(List.of(method.getName(), List.of(method.getParameterTypes())));
                if (java.lang.reflect.Modifier.isPrivate(method.getModifiers())) {
                    signature.add(c);
                }
                methods.put(signature, method);
            }
        }
        return List.copyOf(methods.values());
    }
}
