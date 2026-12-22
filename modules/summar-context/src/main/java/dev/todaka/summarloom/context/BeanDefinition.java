package dev.todaka.summarloom.context;

import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;

/** Describes how a bean is created. Either {@code method} is set, or the class itself is the bean. */
final class BeanDefinition {

    final String name;
    final Type type;
    final Class<?> rawType;
    /** The class or method that carries the annotations. */
    final AnnotatedElement source;
    /** The {@link Bean} method that creates the bean, or null. */
    final Method method;
    /** The bean on which the method is called, or null if the method is static. */
    final String factoryBean;
    /** The instance if it was created outside the container, or null. */
    final Object instance;

    final boolean primary;
    final boolean lazy;
    final boolean prototype;
    final int order;

    private BeanDefinition(String name, Type type, Class<?> rawType, AnnotatedElement source, Method method,
            String factoryBean, Object instance) {
        this.name = name;
        this.type = type;
        this.rawType = rawType;
        this.source = source;
        this.method = method;
        this.factoryBean = factoryBean;
        this.instance = instance;
        this.primary = Annotations.isPresent(source, Primary.class);
        this.lazy = Annotations.isPresent(source, Lazy.class);
        this.prototype = isPrototype(source, name);
        this.order = order(source, rawType);
    }

    static BeanDefinition ofClass(Class<?> type) {
        return new BeanDefinition(name(type), type, type, type, null, null, null);
    }

    static BeanDefinition ofMethod(Method method, String factoryBean) {
        if (method.getReturnType().isPrimitive()) {
            throw new BeansException("@Bean method " + method + " must return an object");
        }
        String name = method.getAnnotation(Bean.class).value();
        return new BeanDefinition(name.isEmpty() ? method.getName() : name, method.getGenericReturnType(),
                method.getReturnType(), method, method, Modifier.isStatic(method.getModifiers()) ? null : factoryBean, null);
    }

    static BeanDefinition ofInstance(String name, Class<?> type, Object instance) {
        return new BeanDefinition(name, type, type, type, null, null, instance);
    }

    private static boolean isPrototype(AnnotatedElement source, String name) {
        var scope = Annotations.find(source, Scope.class);
        return switch (scope == null ? Scope.SINGLETON : scope.value()) {
            case Scope.SINGLETON -> false;
            case Scope.PROTOTYPE -> true;
            default -> throw new BeansException("Unsupported scope '" + scope.value() + "' of bean '" + name + "'");
        };
    }

    private static int order(AnnotatedElement source, Class<?> type) {
        var order = Annotations.find(source, Order.class);
        if (order == null) {
            order = Annotations.find(type, Order.class);
        }
        return order == null ? Integer.MAX_VALUE : order.value();
    }

    /** Returns the name from the stereotype annotation, or the class name with a lower case initial. */
    static String name(Class<?> type) {
        for (var annotation : type.getAnnotations()) {
            Class<?> annotationType = annotation.annotationType();
            if (annotationType == Component.class || Annotations.isPresent(annotationType, Component.class)) {
                try {
                    if (annotationType.getMethod("value").invoke(annotation) instanceof String name
                            && !name.isEmpty()) {
                        return name;
                    }
                } catch (ReflectiveOperationException _) {
                    // A custom stereotype without a name
                }
            }
        }
        String name = type.getName().substring(type.getPackageName().isEmpty() ? 0 : type.getPackageName().length() + 1)
                .replace('$', '.');
        boolean acronym = name.length() > 1 && Character.isUpperCase(name.charAt(0)) && Character.isUpperCase(name.charAt(1));
        return acronym ? name : Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }

    boolean matchesQualifier(String qualifier) {
        var declared = Annotations.find(source, Qualifier.class);
        return name.equals(qualifier) || declared != null && declared.value().equals(qualifier);
    }

    /** Returns the constructor to call, following the rules of Spring. */
    Constructor<?> constructor() {
        Constructor<?>[] constructors = rawType.getDeclaredConstructors();
        if (constructors.length == 1) {
            return constructors[0];
        }
        Constructor<?> selected = null;
        for (Constructor<?> constructor : constructors) {
            if (constructor.isAnnotationPresent(Autowired.class)) {
                if (selected != null) {
                    throw new BeansException("Only one constructor of " + rawType.getName() + " can be @Autowired");
                }
                selected = constructor;
            }
        }
        if (selected != null) {
            return selected;
        }
        try {
            return rawType.getDeclaredConstructor();
        } catch (NoSuchMethodException _) {
            throw new BeansException(rawType.getName() + " has several constructors; mark one with @Autowired");
        }
    }

    @Override
    public String toString() {
        return "'" + name + "' (" + (method != null
                ? method.getDeclaringClass().getSimpleName() + "." + method.getName() + "()"
                : rawType.getName()) + ")";
    }
}
