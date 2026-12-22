package dev.todaka.summarloom.context;

import dev.todaka.summarloom.core.Types;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Collects the bean definitions of an application and evaluates their conditions. */
final class BeanRegistry {

    private final Environment environment;
    private final Map<String, BeanDefinition> definitions = new LinkedHashMap<>();
    private final Set<Class<?>> classes = new HashSet<>();

    BeanRegistry(Environment environment) {
        this.environment = environment;
    }

    void registerInstance(String name, Class<?> type, Object instance) {
        add(BeanDefinition.ofInstance(name, type, instance));
    }

    /**
     * Registers the classes, then the beans declared by their methods. In this order, the conditions
     * on methods see all scanned beans.
     */
    void registerApplication(Collection<Class<?>> types) {
        var registered = new ArrayList<BeanDefinition>();
        types.forEach(type -> registerClass(type, registered));
        registered.forEach(this::registerMethods);
    }

    /** Registers the classes one by one, each together with the beans declared by its methods. */
    void registerAutoConfigurations(Collection<Class<?>> types) {
        for (Class<?> type : types) {
            registerApplication(List.of(type));
        }
    }

    private void registerClass(Class<?> type, List<BeanDefinition> registered) {
        if (!matchesConditions(type, type) || !classes.add(type)) {
            return;
        }
        var definition = BeanDefinition.ofClass(type);
        add(definition);
        registered.add(definition);
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            var imports = Annotations.find(c, Import.class);
            if (imports != null) {
                for (Class<?> imported : imports.value()) {
                    registerClass(imported, registered);
                }
            }
        }
    }

    private void registerMethods(BeanDefinition factory) {
        var methods = new ArrayList<>(Annotations.methods(factory.rawType));
        methods.removeIf(method -> !method.isAnnotationPresent(Bean.class));
        if (methods.isEmpty()) {
            return;
        }
        Map<Class<?>, Map<String, Integer>> order = new LinkedHashMap<>();
        methods.sort(Comparator.comparing((Method method) -> order
                .computeIfAbsent(method.getDeclaringClass(), ClassScanner::methodOrder)
                .getOrDefault(method.getName(), 0)));
        for (Method method : methods) {
            if (matchesConditions(method, method.getReturnType())) {
                add(BeanDefinition.ofMethod(method, factory.name));
            }
        }
    }

    private void add(BeanDefinition definition) {
        BeanDefinition existing = definitions.putIfAbsent(definition.name, definition);
        if (existing != null) {
            throw new BeansException("The bean name '" + definition.name + "' is used by both "
                    + existing + " and " + definition);
        }
    }

    private boolean matchesConditions(AnnotatedElement element, Class<?> type) {
        var profile = Annotations.find(element, Profile.class);
        if (profile != null && !StandardEnvironment.matchesProfiles(profile.value(), environment.getActiveProfiles())) {
            return false;
        }
        var property = Annotations.find(element, ConditionalOnProperty.class);
        if (property != null) {
            String value = environment.getProperty(property.value());
            boolean matches = value == null ? property.matchIfMissing()
                    : property.havingValue().isEmpty() ? !value.equalsIgnoreCase("false")
                    : value.equalsIgnoreCase(property.havingValue());
            if (!matches) {
                return false;
            }
        }
        var missing = Annotations.find(element, ConditionalOnMissingBean.class);
        if (missing != null) {
            Class<?>[] types = missing.value().length > 0 ? missing.value() : new Class<?>[] {type};
            for (Class<?> required : types) {
                if (!find(required, null).isEmpty()) {
                    return false;
                }
            }
        }
        return true;
    }

    /** Returns the matching definitions in order. The qualifier may be null. */
    List<BeanDefinition> find(Type type, String qualifier) {
        return definitions.values().stream()
                .filter(definition -> Types.isAssignable(type, definition.type))
                .filter(definition -> qualifier == null || definition.matchesQualifier(qualifier))
                .sorted(Comparator.comparingInt(definition -> definition.order))
                .toList();
    }

    BeanDefinition get(String name) {
        return definitions.get(name);
    }

    Collection<BeanDefinition> all() {
        return definitions.values();
    }
}
