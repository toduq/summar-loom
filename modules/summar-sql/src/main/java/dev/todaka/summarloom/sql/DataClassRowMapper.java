package dev.todaka.summarloom.sql;

import dev.todaka.summarloom.core.Types;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Maps rows to objects by name. The column {@code created_at} corresponds to the record component,
 * constructor parameter, or property {@code createdAt}. Constructor parameters need a column; other
 * properties without one keep their value.
 */
public final class DataClassRowMapper<T> implements RowMapper<T> {

    private record Property(String name, Type type, Method setter) {}

    private final Class<T> type;
    private final Constructor<?> constructor;
    private final List<Property> parameters = new ArrayList<>();
    private final Map<String, Property> setters = new HashMap<>();

    private DataClassRowMapper(Class<T> type) {
        this.type = type;
        this.constructor = constructor(type);
        for (Parameter parameter : constructor.getParameters()) {
            if (!type.isRecord() && !parameter.isNamePresent()) {
                throw new IllegalArgumentException("The names of the parameters of " + constructor
                        + " are missing. Compile with -parameters");
            }
            parameters.add(new Property(parameter.getName(), parameter.getParameterizedType(), null));
        }
        if (type.isRecord()) {
            // Their names are always available
            parameters.clear();
            for (var component : type.getRecordComponents()) {
                parameters.add(new Property(component.getName(), component.getGenericType(), null));
            }
        } else if (parameters.isEmpty()) {
            for (Method method : type.getMethods()) {
                if (method.getName().startsWith("set") && method.getName().length() > 3
                        && method.getParameterCount() == 1 && !Modifier.isStatic(method.getModifiers())) {
                    method.setAccessible(true);
                    String name = method.getName().substring(3);
                    setters.put(canonical(name), new Property(name, method.getGenericParameterTypes()[0], method));
                }
            }
        }
        constructor.setAccessible(true);
    }

    /** Creates a mapper for a record or class. */
    public static <T> DataClassRowMapper<T> of(Class<T> type) {
        return new DataClassRowMapper<>(type);
    }

    /** Returns a mapper for the type, which may also be that of a single column. */
    static <T> RowMapper<T> forType(Class<T> type) {
        if (!SqlValues.isSimple(type)) {
            return of(type);
        }
        return (resultSet, _) -> {
            if (resultSet.getColumnCount() != 1) {
                throw new IncorrectResultSizeDataAccessException("Expected one column, but there are "
                        + resultSet.getColumnCount());
            }
            return resultSet.getObject(1, type);
        };
    }

    private static Constructor<?> constructor(Class<?> type) {
        if (type.isRecord()) {
            Class<?>[] types = Stream.of(type.getRecordComponents()).map(RecordComponent::getType).toArray(Class<?>[]::new);
            try {
                return type.getDeclaredConstructor(types);
            } catch (NoSuchMethodException e) {
                throw new AssertionError(e);
            }
        }
        Constructor<?>[] constructors = type.getDeclaredConstructors();
        if (constructors.length == 1) {
            return constructors[0];
        }
        try {
            return type.getDeclaredConstructor();
        } catch (NoSuchMethodException _) {
            throw new IllegalArgumentException(type.getName() + " needs a single constructor, or one without parameters");
        }
    }

    private static String canonical(String name) {
        return name.replace("_", "").toLowerCase(Locale.ROOT);
    }

    @Override
    public T mapRow(ResultSet resultSet, int rowNumber) {
        var arguments = new Object[parameters.size()];
        for (int i = 0; i < arguments.length; i++) {
            Property parameter = parameters.get(i);
            arguments[i] = value(resultSet, findColumn(resultSet, parameter.name), parameter);
        }
        try {
            Object instance = constructor.newInstance(arguments);
            for (int column = 1; !setters.isEmpty() && column <= resultSet.getColumnCount(); column++) {
                Property property = setters.get(canonical(resultSet.getColumnLabel(column)));
                if (property != null) {
                    property.setter.invoke(instance, value(resultSet, column, property));
                }
            }
            return type.cast(instance);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException exception) {
                throw exception;
            }
            throw new IllegalStateException("Cannot create " + type.getName(), e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot create " + type.getName(), e);
        }
    }

    private int findColumn(ResultSet resultSet, String name) {
        String canonical = canonical(name);
        for (int column = 1; column <= resultSet.getColumnCount(); column++) {
            if (canonical(resultSet.getColumnLabel(column)).equals(canonical)) {
                return column;
            }
        }
        throw new InvalidDataAccessApiUsageException("The result has no column for '" + name + "' of "
                + type.getName(), null);
    }

    private Object value(ResultSet resultSet, int column, Property property) {
        Class<?> raw = Types.raw(property.type);
        if (raw == Optional.class) {
            return Optional.ofNullable(resultSet.getObject(column,
                    Types.raw(Types.argument(property.type, Optional.class, 0))));
        }
        Object value = resultSet.getObject(column, raw);
        if (value == null && raw.isPrimitive()) {
            throw new TypeMismatchDataAccessException("Column '" + resultSet.getColumnLabel(column)
                    + "' is NULL, but '" + property.name + "' of " + type.getName() + " is primitive", null);
        }
        return value;
    }
}
