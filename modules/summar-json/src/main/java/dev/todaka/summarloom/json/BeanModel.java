package dev.todaka.summarloom.json;

import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The JSON properties of a record or a JavaBean.
 *
 * @param constructor the canonical constructor of a record, the no-argument constructor of a bean,
 *     or null if instances cannot be created
 */
record BeanModel(Class<?> type, Constructor<?> constructor, List<Property> properties, boolean omitNulls) {

    /** A property. For records, {@code index} is the position of the constructor parameter. */
    record Property(String name, Type type, Method getter, Method setter, int index, boolean ignored) {

        Object get(Object bean) {
            try {
                return getter.invoke(bean);
            } catch (InvocationTargetException e) {
                throw new JsonException("Failed to read " + getter, e.getCause());
            } catch (IllegalAccessException e) {
                throw new JsonException("Cannot access " + getter, e);
            }
        }
    }

    private static final ClassValue<BeanModel> CACHE = new ClassValue<>() {
        @Override
        protected BeanModel computeValue(Class<?> type) {
            return create(type);
        }
    };

    static BeanModel of(Class<?> type) {
        return CACHE.get(type);
    }

    private static BeanModel create(Class<?> type) {
        // Never expose the internals of JDK classes by accident
        if (type.getClassLoader() == null || type.getClassLoader() == ClassLoader.getPlatformClassLoader()) {
            throw new JsonException("No JSON mapping for " + type.getName());
        }
        var include = type.getAnnotation(JsonInclude.class);
        boolean omitNulls = include != null && include.value() == JsonInclude.Include.NON_NULL;
        try {
            return type.isRecord() ? ofRecord(type, omitNulls) : ofBean(type, omitNulls);
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw e instanceof JsonException j ? j : new JsonException("Cannot map " + type.getName(), e);
        }
    }

    private static BeanModel ofRecord(Class<?> type, boolean omitNulls) throws ReflectiveOperationException {
        RecordComponent[] components = type.getRecordComponents();
        var parameterTypes = new Class<?>[components.length];
        var properties = new ArrayList<Property>();
        for (int i = 0; i < components.length; i++) {
            RecordComponent component = components[i];
            parameterTypes[i] = component.getType();
            Method getter = component.getAccessor();
            getter.setAccessible(true);
            Field field = type.getDeclaredField(component.getName());
            properties.add(new Property(name(component.getName(), field, getter), component.getGenericType(),
                    getter, null, i, ignored(field, getter)));
        }
        Constructor<?> constructor = type.getDeclaredConstructor(parameterTypes);
        constructor.setAccessible(true);
        return new BeanModel(type, constructor, properties, omitNulls);
    }

    private static BeanModel ofBean(Class<?> type, boolean omitNulls) {
        var fields = new LinkedHashMap<String, Field>();
        collectFields(type, fields);
        Map<String, Method> getters = new TreeMap<>();
        Map<String, Method> setters = new HashMap<>();
        for (Method method : type.getMethods()) {
            if (Modifier.isStatic(method.getModifiers()) || method.isBridge()
                    || method.getDeclaringClass() == Object.class) {
                continue;
            }
            String name = method.getName();
            if (method.getParameterCount() == 0 && method.getReturnType() != void.class) {
                if (name.startsWith("get") && name.length() > 3) {
                    getters.put(decapitalize(name.substring(3)), method);
                } else if (name.startsWith("is") && name.length() > 2 && method.getReturnType() == boolean.class) {
                    getters.put(decapitalize(name.substring(2)), method);
                }
            } else if (method.getParameterCount() == 1 && name.startsWith("set") && name.length() > 3) {
                setters.put(decapitalize(name.substring(3)), method);
            }
        }

        // Fields first to follow the declaration order, which reflection does not guarantee for methods
        var names = new java.util.LinkedHashSet<String>(fields.keySet());
        names.addAll(getters.keySet());
        names.addAll(new java.util.TreeSet<>(setters.keySet()));
        var properties = new ArrayList<Property>();
        for (String name : names) {
            Method getter = getters.get(name);
            Method setter = setters.get(name);
            if (getter == null && setter == null) {
                continue;
            }
            if (getter != null) {
                getter.setAccessible(true);
            }
            if (setter != null) {
                setter.setAccessible(true);
            }
            Type propertyType = setter != null ? setter.getGenericParameterTypes()[0] : getter.getGenericReturnType();
            Field field = fields.get(name);
            properties.add(new Property(name(name, field, getter, setter), propertyType,
                    getter, setter, -1, ignored(field, getter, setter)));
        }

        Constructor<?> constructor = null;
        if (!Modifier.isAbstract(type.getModifiers())) {
            try {
                constructor = type.getDeclaredConstructor();
                constructor.setAccessible(true);
            } catch (NoSuchMethodException _) {
                // Can still be written
            }
        }
        return new BeanModel(type, constructor, properties, omitNulls);
    }

    private static void collectFields(Class<?> type, Map<String, Field> fields) {
        if (type == null || type == Object.class) {
            return;
        }
        collectFields(type.getSuperclass(), fields);
        for (Field field : type.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers()) && !field.isSynthetic()) {
                fields.put(field.getName(), field);
            }
        }
    }

    private static String name(String defaultName, AnnotatedElement... elements) {
        for (AnnotatedElement element : elements) {
            if (element != null && element.isAnnotationPresent(JsonProperty.class)) {
                return element.getAnnotation(JsonProperty.class).value();
            }
        }
        return defaultName;
    }

    private static boolean ignored(AnnotatedElement... elements) {
        for (AnnotatedElement element : elements) {
            if (element != null && element.isAnnotationPresent(JsonIgnore.class)) {
                return true;
            }
        }
        return false;
    }

    private static String decapitalize(String name) {
        // "URL" stays as it is, following the JavaBeans convention
        if (name.length() > 1 && Character.isUpperCase(name.charAt(0)) && Character.isUpperCase(name.charAt(1))) {
            return name;
        }
        return Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }

    Collection<Property> readable() {
        return properties.stream().filter(p -> p.getter() != null && !p.ignored()).toList();
    }
}
