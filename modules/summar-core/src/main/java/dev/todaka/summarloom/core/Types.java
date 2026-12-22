package dev.todaka.summarloom.core;

import java.lang.reflect.Array;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;

/** Helpers for working with generic types through reflection. */
public final class Types {

    private Types() {}

    /** Returns the erasure of the type. */
    public static Class<?> raw(Type type) {
        return switch (type) {
            case Class<?> c -> c;
            case ParameterizedType p -> (Class<?>) p.getRawType();
            case GenericArrayType a -> Array.newInstance(raw(a.getGenericComponentType()), 0).getClass();
            case WildcardType w -> raw(w.getUpperBounds()[0]);
            case TypeVariable<?> v -> raw(v.getBounds()[0]);
            default -> throw new IllegalArgumentException("Unsupported type: " + type);
        };
    }

    /**
     * Returns the type argument at the index as declared by the given generic class or interface.
     * For example, the argument of {@code Iterable} for {@code ArrayList<String>} is {@code String}.
     * Returns {@code Object} if the type is raw.
     */
    public static Type argument(Type type, Class<?> declaring, int index) {
        return supertype(type, declaring) instanceof ParameterizedType p
                ? upperBound(p.getActualTypeArguments()[index])
                : Object.class;
    }

    private static Type upperBound(Type type) {
        return switch (type) {
            case WildcardType w -> upperBound(w.getUpperBounds()[0]);
            case TypeVariable<?> v -> raw(v);
            default -> type;
        };
    }

    /** Replaces the type variables declared by the class of {@code owner} with its actual arguments. */
    public static Type resolve(Type type, Type owner) {
        return substitute(type, variables(owner));
    }

    private static Map<TypeVariable<?>, Type> variables(Type owner) {
        var variables = new HashMap<TypeVariable<?>, Type>();
        if (owner instanceof ParameterizedType p) {
            var parameters = raw(p).getTypeParameters();
            for (int i = 0; i < parameters.length; i++) {
                variables.put(parameters[i], p.getActualTypeArguments()[i]);
            }
        }
        return variables;
    }

    private static Type substitute(Type type, Map<TypeVariable<?>, Type> variables) {
        return switch (type) {
            case TypeVariable<?> v -> variables.getOrDefault(v, v);
            case ParameterizedType p -> new Parameterized(raw(p), Arrays.stream(p.getActualTypeArguments())
                    .map(argument -> substitute(argument, variables)).toArray(Type[]::new));
            case GenericArrayType a -> {
                Type component = substitute(a.getGenericComponentType(), variables);
                yield component instanceof Class<?> c ? c.arrayType() : new GenericArray(component);
            }
            case WildcardType w -> substitute(w.getUpperBounds()[0], variables);
            default -> type;
        };
    }

    /** Views the type as one of its superclasses or interfaces, or returns null if it is not a subtype. */
    public static Type supertype(Type type, Class<?> target) {
        Class<?> raw = raw(type);
        if (raw == target) {
            return type;
        }
        if (!target.isAssignableFrom(raw)) {
            return null;
        }
        for (Type parent : raw.getGenericInterfaces()) {
            Type found = supertype(resolve(parent, type), target);
            if (found != null) {
                return found;
            }
        }
        return raw.getGenericSuperclass() == null
                ? target // Object as seen from an interface
                : supertype(resolve(raw.getGenericSuperclass(), type), target);
    }

    /** Tells whether a value of the source type can be used as the target type, including type arguments. */
    public static boolean isAssignable(Type target, Type source) {
        Class<?> rawTarget = raw(target);
        if (!rawTarget.isAssignableFrom(raw(source))) {
            return false;
        }
        if (!(target instanceof ParameterizedType expected)
                || !(supertype(source, rawTarget) instanceof ParameterizedType actual)) {
            return true;
        }
        Type[] expectedArguments = expected.getActualTypeArguments();
        Type[] actualArguments = actual.getActualTypeArguments();
        for (int i = 0; i < expectedArguments.length; i++) {
            if (!containsArgument(expectedArguments[i], actualArguments[i])) {
                return false;
            }
        }
        return true;
    }

    private static boolean containsArgument(Type expected, Type actual) {
        if (actual instanceof TypeVariable<?> || expected instanceof TypeVariable<?>) {
            return true;
        }
        if (expected instanceof WildcardType wildcard) {
            return Arrays.stream(wildcard.getUpperBounds()).allMatch(bound -> isAssignable(bound, actual))
                    && Arrays.stream(wildcard.getLowerBounds()).allMatch(bound -> isAssignable(actual, bound));
        }
        return raw(expected) == raw(actual) && isAssignable(expected, actual);
    }

    /** Creates a parameterized type such as {@code List<String>}. */
    public static ParameterizedType parameterized(Class<?> raw, Type... arguments) {
        return new Parameterized(raw, arguments);
    }

    private record Parameterized(Class<?> raw, Type[] arguments) implements ParameterizedType {
        @Override
        public Type[] getActualTypeArguments() {
            return arguments.clone();
        }

        @Override
        public Type getRawType() {
            return raw;
        }

        @Override
        public Type getOwnerType() {
            return raw.getDeclaringClass();
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof ParameterizedType p && p.getRawType() == raw
                    && Arrays.equals(p.getActualTypeArguments(), arguments);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(arguments) ^ raw.hashCode();
        }

        @Override
        public String toString() {
            return raw.getName() + Arrays.stream(arguments).map(Type::getTypeName)
                    .collect(Collectors.joining(", ", "<", ">"));
        }
    }

    private record GenericArray(Type getGenericComponentType) implements GenericArrayType {}
}
