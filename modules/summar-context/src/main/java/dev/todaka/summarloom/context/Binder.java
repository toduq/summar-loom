package dev.todaka.summarloom.context;

import dev.todaka.summarloom.core.Types;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * Binds flat properties to Java objects. Records are created through their constructor, other
 * classes through a no-argument constructor and setters.
 */
public final class Binder {

    private static final int MAX_DEPTH = 32;

    /** In the order of their precedence. */
    private final List<PropertySource> sources;
    private final UnaryOperator<String> resolver;

    Binder(List<PropertySource> sources, UnaryOperator<String> resolver) {
        this.sources = sources;
        this.resolver = resolver;
    }

    /** Creates a binder for request parameters. Repeated parameters are bound to collections. */
    public static Binder ofParameters(Map<String, List<String>> parameters) {
        var source = new PropertySource();
        parameters.forEach((name, values) -> {
            if (values.size() == 1) {
                source.put(name, values.getFirst());
            } else {
                for (int i = 0; i < values.size(); i++) {
                    source.put(name + "[" + i + "]", values.get(i));
                }
            }
        });
        return new Binder(List.of(source), UnaryOperator.identity());
    }

    /**
     * Creates an object from the properties below the prefix.
     *
     * @throws BindException if a value does not match its type
     */
    public <T> T bind(String prefix, Class<T> type) {
        return type.cast(create(prefix, type, 0));
    }

    /** Calls the setters of an existing object. */
    void bindInto(String prefix, Object bean) {
        callSetters(prefix, bean, 0);
    }

    private Object create(String name, Class<?> type, int depth) {
        if (depth > MAX_DEPTH) {
            throw new BindException(name, "Nested too deeply", null);
        }
        Constructor<?> constructor = constructor(name, type);
        try {
            constructor.setAccessible(true);
            Parameter[] parameters = constructor.getParameters();
            var arguments = new Object[parameters.length];
            for (int i = 0; i < parameters.length; i++) {
                Parameter parameter = parameters[i];
                if (!parameter.isNamePresent()) {
                    throw new BindException(name, "The parameter names of " + type.getName()
                            + " are missing; compile it with -parameters", null);
                }
                String child = child(name, parameter.getName());
                Object value = value(child, parameter.getParameterizedType(), null, depth);
                var defaultValue = parameter.getAnnotation(DefaultValue.class);
                if (value == null && defaultValue != null) {
                    value = convert(child, defaultValue.value(), parameter.getParameterizedType());
                }
                arguments[i] = value != null ? value : emptyValue(parameter.getType());
            }
            Object bean = constructor.newInstance(arguments);
            if (parameters.length == 0) {
                callSetters(name, bean, depth);
            }
            return bean;
        } catch (InvocationTargetException e) {
            throw new BindException(name, String.valueOf(e.getCause().getMessage()), e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new BindException(name, "Cannot create " + type.getName(), e);
        }
    }

    private static Constructor<?> constructor(String name, Class<?> type) {
        Constructor<?>[] constructors = type.getDeclaredConstructors();
        if (type.isInterface() || Modifier.isAbstract(type.getModifiers()) || type.getName().startsWith("java.")) {
            throw new BindException(name, "Unsupported type " + type.getName(), null);
        }
        if (type.isRecord()) {
            var components = type.getRecordComponents();
            for (Constructor<?> constructor : constructors) {
                var types = constructor.getParameterTypes();
                boolean canonical = types.length == components.length;
                for (int i = 0; canonical && i < types.length; i++) {
                    canonical = types[i] == components[i].getType();
                }
                if (canonical) {
                    return constructor;
                }
            }
        }
        if (constructors.length == 1) {
            return constructors[0];
        }
        for (Constructor<?> constructor : constructors) {
            if (constructor.getParameterCount() == 0) {
                return constructor;
            }
        }
        throw new BindException(name, type.getName() + " needs a no-argument constructor or a single constructor", null);
    }

    private void callSetters(String name, Object bean, int depth) {
        for (Method method : bean.getClass().getMethods()) {
            String methodName = method.getName();
            if (!methodName.startsWith("set") || methodName.length() == 3 || method.getParameterCount() != 1
                    || Modifier.isStatic(method.getModifiers()) || method.isBridge()) {
                continue;
            }
            String property = Character.toLowerCase(methodName.charAt(3)) + methodName.substring(4);
            String child = child(name, property);
            try {
                Object existing = existingValue(bean, methodName.substring(3), method.getParameterTypes()[0]);
                Object value = value(child, method.getGenericParameterTypes()[0], existing, depth);
                if (value != null) {
                    method.setAccessible(true);
                    method.invoke(bean, value);
                }
            } catch (InvocationTargetException e) {
                throw new BindException(child, String.valueOf(e.getCause().getMessage()), e.getCause());
            } catch (IllegalAccessException e) {
                throw new BindException(child, "Cannot access " + method, e);
            }
        }
    }

    /** Returns the current value of a nested object, so that its defaults are kept. */
    private static Object existingValue(Object bean, String property, Class<?> type)
            throws IllegalAccessException, InvocationTargetException {
        if (type.getName().startsWith("java.") || ConversionService.isSimple(type) || type.isRecord()) {
            return null;
        }
        try {
            Method getter = bean.getClass().getMethod("get" + property);
            getter.setAccessible(true);
            return getter.invoke(bean);
        } catch (NoSuchMethodException _) {
            return null;
        }
    }

    /** Returns null if there is no property for the value. */
    private Object value(String name, Type type, Object existing, int depth) {
        Class<?> raw = Types.raw(type);
        if (raw == Optional.class) {
            return Optional.ofNullable(value(name, Types.argument(type, Optional.class, 0), null, depth));
        }
        String canonical = PropertySource.canonical(name);
        boolean collection = raw.isArray() || Collection.class.isAssignableFrom(raw) || raw == Iterable.class;
        if (collection || ConversionService.canConvert(type)) {
            for (PropertySource source : sources) {
                // The first source that defines a collection replaces those of the others
                if (collection && !source.below(canonical).isEmpty()) {
                    return elements(name, type, raw, source, depth);
                }
                String text = source.get(canonical);
                if (text != null) {
                    text = resolver.apply(text);
                    boolean absent = text.isEmpty() && raw != String.class && raw != Object.class && !collection;
                    return absent ? null : convert(name, text, type);
                }
            }
            return null;
        }
        if (sources.stream().allMatch(source -> source.below(canonical).isEmpty())) {
            return null;
        }
        if (raw == Map.class) {
            return map(name, canonical, type, depth);
        }
        if (existing != null) {
            callSetters(name, existing, depth + 1);
            return existing;
        }
        return create(name, raw, depth + 1);
    }

    private Object elements(String name, Type type, Class<?> raw, PropertySource source, int depth) {
        Type elementType = raw.isArray() ? raw.getComponentType() : Types.argument(type, Iterable.class, 0);
        var single = new Binder(List.of(source), resolver);
        var elements = new ArrayList<Object>();
        while (true) {
            String child = name + "[" + elements.size() + "]";
            Object element = single.value(child, elementType, null, depth);
            if (element == null) {
                break;
            }
            elements.add(element);
        }
        if (raw.isArray()) {
            Object array = Array.newInstance(raw.getComponentType(), elements.size());
            for (int i = 0; i < elements.size(); i++) {
                Array.set(array, i, elements.get(i));
            }
            return array;
        }
        if (raw.isAssignableFrom(ArrayList.class)) {
            return elements;
        }
        if (raw == Set.class) {
            return new LinkedHashSet<>(elements);
        }
        throw new BindException(name, "Unsupported type " + type.getTypeName(), null);
    }

    private Map<Object, Object> map(String name, String canonical, Type type, int depth) {
        Type keyType = Types.argument(type, Map.class, 0);
        Type valueType = Types.argument(type, Map.class, 1);
        boolean simple = ConversionService.canConvert(valueType);
        int segments = (int) canonical.chars().filter(c -> c == '.').count() + 1;
        var map = new LinkedHashMap<Object, Object>();
        for (PropertySource source : sources) {
            for (PropertySource.Entry entry : source.below(canonical).values()) {
                // Keys keep their original spelling. For simple values they can contain dots
                String key = entry.name().split("\\.", segments + 1)[segments];
                if (!simple && key.indexOf('.') >= 0) {
                    key = key.substring(0, key.indexOf('.'));
                }
                Object typedKey = convert(name, key, keyType);
                if (!map.containsKey(typedKey)) {
                    map.put(typedKey, value(child(name, key), valueType, null, depth));
                }
            }
        }
        return map;
    }

    private static Object convert(String name, String text, Type type) {
        try {
            return ConversionService.convert(text, type);
        } catch (IllegalArgumentException e) {
            // The value stays out of the message because it may be confidential
            throw new BindException(name, e.getMessage(), e);
        }
    }

    private static Object emptyValue(Class<?> type) {
        return type.isPrimitive() ? Array.get(Array.newInstance(type, 1), 0) : null;
    }

    private static String child(String prefix, String name) {
        return prefix.isEmpty() ? name : prefix + "." + name;
    }
}
