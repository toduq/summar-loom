package dev.todaka.summarloom.web.validation;

import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Checks the constraints that are declared by annotations on fields and record components. */
public final class Validator {

    private static final java.util.regex.Pattern EMAIL =
            java.util.regex.Pattern.compile("[^\\s@\"]{1,64}@[^\\s@.]{1,63}(\\.[^\\s@.]{1,63}){0,20}");

    /** The fields that need to be examined. */
    private static final ClassValue<List<Field>> FIELDS = new ClassValue<>() {
        @Override
        protected List<Field> computeValue(Class<?> type) {
            var fields = new ArrayList<Field>();
            for (Class<?> c = type; c != null && c.getClassLoader() != null; c = c.getSuperclass()) {
                for (Field field : c.getDeclaredFields()) {
                    if (!Modifier.isStatic(field.getModifiers()) && isConstrained(field)) {
                        field.setAccessible(true);
                        fields.add(field);
                    }
                }
            }
            return List.copyOf(fields);
        }
    };

    private Validator() {}

    /** Tells whether the element carries a constraint or {@link Valid}. */
    public static boolean isConstrained(AnnotatedElement element) {
        for (Annotation annotation : element.getAnnotations()) {
            if (annotation.annotationType().getPackage() == Validator.class.getPackage()) {
                return true;
            }
        }
        return false;
    }

    /** Checks an object and everything that is reachable from it through {@link Valid}. */
    public static List<ConstraintViolation> validate(Object object) {
        var violations = new ArrayList<ConstraintViolation>();
        cascade(object, "", violations, Collections.newSetFromMap(new IdentityHashMap<>()));
        return violations;
    }

    /** Checks a value against the constraints declared by an element, such as a method parameter. */
    public static List<ConstraintViolation> validate(Object value, AnnotatedElement element, String name) {
        var violations = new ArrayList<ConstraintViolation>();
        check(value, element, name, violations);
        return violations;
    }

    private static void cascade(Object value, String path, List<ConstraintViolation> violations, Set<Object> visited) {
        switch (value) {
            case null -> { }
            case Optional<?> optional -> cascade(optional.orElse(null), path, violations, visited);
            case Iterable<?> elements -> {
                int i = 0;
                for (Object element : elements) {
                    cascade(element, path + "[" + i++ + "]", violations, visited);
                }
            }
            case Object[] elements -> {
                for (int i = 0; i < elements.length; i++) {
                    cascade(elements[i], path + "[" + i + "]", violations, visited);
                }
            }
            case Map<?, ?> map -> map.forEach((key, element) ->
                    cascade(element, path + "[" + key + "]", violations, visited));
            default -> {
                if (visited.add(value)) {
                    checkFields(value, path, violations, visited);
                }
            }
        }
    }

    private static void checkFields(Object object, String path, List<ConstraintViolation> violations,
            Set<Object> visited) {
        for (Field field : FIELDS.get(object.getClass())) {
            Object value;
            try {
                value = field.get(object);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("Cannot read " + field, e);
            }
            String name = path.isEmpty() ? field.getName() : path + "." + field.getName();
            check(value, field, name, violations);
            if (field.isAnnotationPresent(Valid.class)) {
                cascade(value, name, violations, visited);
            }
        }
    }

    private static void check(Object declared, AnnotatedElement element, String name,
            List<ConstraintViolation> violations) {
        Object value = declared instanceof Optional<?> optional ? optional.orElse(null) : declared;
        for (Annotation annotation : element.getAnnotations()) {
            String message = switch (annotation) {
                case NotNull c when value == null -> c.message();
                case NotBlank c when value == null || value.toString().isBlank() -> c.message();
                case NotEmpty c when value == null || size(value, c) == 0 -> c.message();
                case Size c when value != null && (size(value, c) < c.min() || size(value, c) > c.max()) ->
                        c.message().replace("{min}", "" + c.min()).replace("{max}", "" + c.max());
                case Min c when value != null && compare(value, c.value(), c) < 0 ->
                        c.message().replace("{value}", "" + c.value());
                case Max c when value != null && compare(value, c.value(), c) > 0 ->
                        c.message().replace("{value}", "" + c.value());
                case Positive c when value != null && compare(value, 0, c) <= 0 -> c.message();
                case PositiveOrZero c when value != null && compare(value, 0, c) < 0 -> c.message();
                case Email c when value != null && !EMAIL.matcher(value.toString()).matches() -> c.message();
                case Pattern c when value != null && !value.toString().matches(c.regexp()) ->
                        c.message().replace("{regexp}", c.regexp());
                default -> null;
            };
            if (message != null) {
                violations.add(new ConstraintViolation(name, message));
            }
        }
    }

    private static int size(Object value, Annotation constraint) {
        return switch (value) {
            case CharSequence text -> text.length();
            case Collection<?> collection -> collection.size();
            case Map<?, ?> map -> map.size();
            case Object array when array.getClass().isArray() -> Array.getLength(array);
            default -> throw unsupported(value, constraint);
        };
    }

    private static int compare(Object value, long limit, Annotation constraint) {
        return switch (value) {
            case BigDecimal decimal -> decimal.compareTo(BigDecimal.valueOf(limit));
            case BigInteger integer -> integer.compareTo(BigInteger.valueOf(limit));
            case Double number -> Double.compare(number, limit);
            case Float number -> Double.compare(number, limit);
            case Number number -> Long.compare(number.longValue(), limit);
            default -> throw unsupported(value, constraint);
        };
    }

    private static IllegalStateException unsupported(Object value, Annotation constraint) {
        return new IllegalStateException("@" + constraint.annotationType().getSimpleName()
                + " cannot be applied to " + value.getClass().getName());
    }
}
