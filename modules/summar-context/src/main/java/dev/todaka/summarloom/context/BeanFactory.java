package dev.todaka.summarloom.context;

import dev.todaka.summarloom.core.Types;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Parameter;
import java.lang.reflect.Type;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Creates beans, injects their dependencies, and destroys them. */
final class BeanFactory {

    private static final System.Logger LOG = System.getLogger(BeanFactory.class.getName());

    /** Something to be injected. {@code name} selects among several candidates. */
    private record Dependency(Type type, AnnotatedElement annotations, String name, String description) {
        Dependency withType(Type type) {
            return new Dependency(type, annotations, name, description);
        }
    }

    private record Destruction(String beanName, List<Callback> callbacks) {}

    @FunctionalInterface
    private interface Callback {
        void run() throws Exception;
    }

    private final BeanRegistry registry;
    private final StandardEnvironment environment;
    private final Map<String, Object> singletons = new ConcurrentHashMap<>();
    private final Deque<Destruction> destructions = new ArrayDeque<>();

    /** Guards the creation of beans, including the two fields below. */
    private final ReentrantLock lock = new ReentrantLock();
    private final LinkedHashSet<String> inCreation = new LinkedHashSet<>();
    /** Empty while the interceptors themselves are created. */
    private List<MethodInterceptor> interceptors = List.of();
    /** The bean whose {@link Bean} method is about to be called by the container. */
    private String invokedMethod;

    BeanFactory(BeanRegistry registry, StandardEnvironment environment) {
        this.registry = registry;
        this.environment = environment;
    }

    void createSingletons() {
        List<BeanDefinition> definitions = registry.find(MethodInterceptor.class, null);
        if (!definitions.isEmpty()) {
            var found = definitions.stream().map(definition -> (MethodInterceptor) get(definition)).toList();
            singletons.forEach((name, bean) -> checkNotIntercepted(registry.get(name), bean, found,
                    "is needed by the interceptor itself"));
            interceptors = found;
        }
        for (BeanDefinition definition : List.copyOf(registry.all())) {
            if (!definition.lazy && !definition.prototype) {
                get(definition);
            }
        }
    }

    /** Returns the beans that have been created so far. */
    <T> List<T> created(Class<T> type) {
        return registry.all().stream()
                .sorted(java.util.Comparator.comparingInt(definition -> definition.order))
                .map(definition -> singletons.get(definition.name))
                .filter(type::isInstance)
                .map(type::cast)
                .toList();
    }

    Object get(BeanDefinition definition) {
        Object existing = singletons.get(definition.name);
        if (existing != null) {
            return existing;
        }
        lock.lock();
        try {
            existing = singletons.get(definition.name);
            if (existing != null) {
                return existing;
            }
            if (!inCreation.add(definition.name)) {
                var cycle = new ArrayList<>(inCreation);
                cycle = new ArrayList<>(cycle.subList(cycle.indexOf(definition.name), cycle.size()));
                cycle.add(definition.name);
                throw new BeansException("Circular dependency: " + String.join(" -> ", cycle));
            }
            try {
                Object bean = create(definition);
                if (!definition.prototype) {
                    singletons.put(definition.name, bean);
                }
                return bean;
            } finally {
                inCreation.remove(definition.name);
            }
        } finally {
            lock.unlock();
        }
    }

    Object get(String name) {
        BeanDefinition definition = registry.get(name);
        if (definition == null) {
            throw new NoSuchBeanDefinitionException("No bean named '" + name + "'");
        }
        return get(definition);
    }

    Object get(Type type) {
        return resolve(new Dependency(type, null, null, "getBean()"), true);
    }

    private Object create(BeanDefinition definition) {
        if (definition.instance != null) {
            return definition.instance;
        }
        try {
            Object bean = instantiate(definition);
            if (definition.method != null) {
                checkNotIntercepted(definition, bean, interceptors, "is created by a @Bean method");
            }
            var properties = definition.source.getAnnotation(ConfigurationProperties.class);
            if (properties != null && definition.method != null) {
                environment.binder().bindInto(properties.value(), bean);
            }
            inject(bean);
            initialize(definition, bean);
            return bean;
        } catch (BeansException e) {
            throw e;
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof BeansException nested) {
                throw nested;
            }
            throw failure(definition, e.getCause());
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw failure(definition, e);
        }
    }

    private static BeansException failure(BeanDefinition definition, Throwable cause) {
        return new BeansException("Cannot create bean " + definition + ": " + cause, cause);
    }

    private Object instantiate(BeanDefinition definition) throws ReflectiveOperationException {
        if (definition.method != null) {
            return callBeanMethod(definition);
        }
        Class<?> type = definition.rawType;
        var properties = type.getAnnotation(ConfigurationProperties.class);
        if (properties != null) {
            return environment.binder().bind(properties.value(), type);
        }
        Constructor<?> constructor = definition.constructor();
        Object[] arguments = arguments(constructor);
        if (ConfigurationProxy.isNeeded(type)) {
            if (!InterceptingProxy.interceptedMethods(type, interceptors).isEmpty()) {
                throw new BeansException("The methods of @Configuration class " + type.getName()
                        + " cannot be intercepted");
            }
            return ConfigurationProxy.create(constructor, arguments,
                    methodName -> beanForMethodCall(definition.name, methodName));
        }
        var intercepted = InterceptingProxy.interceptedMethods(type, interceptors);
        if (!intercepted.isEmpty()) {
            return InterceptingProxy.create(constructor, arguments, intercepted);
        }
        constructor.setAccessible(true);
        return constructor.newInstance(arguments);
    }

    /** Fails instead of silently ignoring annotations such as those for transactions. */
    private static void checkNotIntercepted(BeanDefinition definition, Object bean,
            List<MethodInterceptor> interceptors, String reason) {
        if (bean.getClass().getClassLoader() == null || interceptors.isEmpty()) {
            return;
        }
        var methods = InterceptingProxy.interceptedMethods(bean.getClass(), interceptors);
        if (!methods.isEmpty()) {
            throw new BeansException(methods.keySet().iterator().next() + " cannot be intercepted, because bean "
                    + definition + " " + reason);
        }
    }

    private Object callBeanMethod(BeanDefinition definition) throws ReflectiveOperationException {
        Method method = definition.method;
        Object factory = definition.factoryBean == null ? null : get(definition.factoryBean);
        Object[] arguments = arguments(method);
        method.setAccessible(true);
        String previous = invokedMethod;
        invokedMethod = method.getName();
        try {
            Object bean = method.invoke(factory, arguments);
            if (bean == null) {
                throw new BeansException("@Bean method " + method + " returned null");
            }
            return bean;
        } finally {
            invokedMethod = previous;
        }
    }

    /** Called at the beginning of every {@link Bean} method of a {@link Configuration} class. */
    private Object beanForMethodCall(String factoryBean, String methodName) {
        if (lock.isHeldByCurrentThread() && methodName.equals(invokedMethod)) {
            // The call comes from the container itself; run the original method, but only once
            invokedMethod = null;
            return null;
        }
        for (BeanDefinition definition : registry.all()) {
            if (factoryBean.equals(definition.factoryBean) && definition.method.getName().equals(methodName)) {
                return get(definition);
            }
        }
        // The conditions of the bean did not match
        return null;
    }

    private Object[] arguments(Executable executable) {
        Parameter[] parameters = executable.getParameters();
        Type[] types = executable.getGenericParameterTypes();
        var arguments = new Object[parameters.length];
        for (int i = 0; i < parameters.length; i++) {
            Parameter parameter = parameters[i];
            // The generic types lack implicit parameters, such as the outer instance
            Type type = types.length == parameters.length ? types[i] : parameter.getType();
            arguments[i] = resolve(new Dependency(type, parameter,
                    parameter.isNamePresent() ? parameter.getName() : null,
                    "parameter " + i + " of " + executable), true);
        }
        return arguments;
    }

    private void inject(Object bean) throws ReflectiveOperationException {
        var hierarchy = new ArrayList<Class<?>>();
        for (Class<?> c = bean.getClass(); c != null && c.getClassLoader() != null; c = c.getSuperclass()) {
            hierarchy.addFirst(c);
        }
        for (Class<?> type : hierarchy) {
            for (Field field : type.getDeclaredFields()) {
                var autowired = field.getAnnotation(Autowired.class);
                if (autowired == null && !field.isAnnotationPresent(Value.class)) {
                    continue;
                }
                if (Modifier.isStatic(field.getModifiers()) || Modifier.isFinal(field.getModifiers())) {
                    throw new BeansException("Cannot inject into static or final field " + field);
                }
                Object value = resolve(new Dependency(field.getGenericType(), field, field.getName(), "field " + field),
                        autowired == null || autowired.required());
                if (value != null) {
                    field.setAccessible(true);
                    field.set(bean, value);
                }
            }
        }
        if (hierarchy.isEmpty()) {
            return;
        }
        for (Method method : Annotations.methods(bean.getClass())) {
            var autowired = method.getAnnotation(Autowired.class);
            if (autowired == null || Modifier.isStatic(method.getModifiers())) {
                continue;
            }
            Object[] arguments;
            try {
                arguments = arguments(method);
            } catch (NoSuchBeanDefinitionException e) {
                if (autowired.required()) {
                    throw e;
                }
                continue;
            }
            method.setAccessible(true);
            method.invoke(bean, arguments);
        }
    }

    private void initialize(BeanDefinition definition, Object bean) throws ReflectiveOperationException {
        var callbacks = new ArrayList<Callback>();
        for (Method method : bean.getClass().getClassLoader() == null
                ? List.<Method>of() : Annotations.methods(bean.getClass())) {
            if (method.isAnnotationPresent(PreDestroy.class)) {
                callbacks.add(() -> call(method, bean));
            }
        }
        String destroyMethod = "";
        String initMethod = "";
        if (definition.method != null) {
            var annotation = definition.method.getAnnotation(Bean.class);
            initMethod = annotation.initMethod();
            destroyMethod = annotation.destroyMethod();
        }
        if (!destroyMethod.isEmpty()) {
            Method method = bean.getClass().getMethod(destroyMethod);
            callbacks.add(() -> call(method, bean));
        } else if (bean instanceof AutoCloseable closeable) {
            callbacks.add(closeable::close);
        }
        // Registered before initialization, so that a failure still releases what was acquired
        if (!callbacks.isEmpty() && !definition.prototype) {
            destructions.push(new Destruction(definition.name, callbacks));
        }

        for (Method method : bean.getClass().getClassLoader() == null
                ? List.<Method>of() : Annotations.methods(bean.getClass())) {
            if (method.isAnnotationPresent(PostConstruct.class)) {
                call(method, bean);
            }
        }
        if (!initMethod.isEmpty()) {
            call(bean.getClass().getMethod(initMethod), bean);
        }
    }

    private static void call(Method method, Object bean) throws ReflectiveOperationException {
        method.setAccessible(true);
        method.invoke(bean);
    }

    private Object resolve(Dependency dependency, boolean required) {
        AnnotatedElement annotations = dependency.annotations;
        if (annotations != null) {
            var value = Annotations.find(annotations, Value.class);
            if (value != null) {
                return resolveValue(value.value(), dependency);
            }
        }
        Class<?> raw = Types.raw(dependency.type);
        if (raw == Optional.class) {
            Type type = Types.argument(dependency.type, Optional.class, 0);
            return Optional.ofNullable(resolve(dependency.withType(type), false));
        }
        if (raw == ObjectProvider.class) {
            return new Provider(dependency.withType(Types.argument(dependency.type, ObjectProvider.class, 0)));
        }

        List<BeanDefinition> candidates = candidates(dependency);
        if (candidates.isEmpty()) {
            Object collection = resolveCollection(dependency, raw);
            if (collection != null) {
                return collection;
            }
            if (required) {
                throw new NoSuchBeanDefinitionException("No bean of type " + dependency.type.getTypeName()
                        + " found, required by " + dependency.description);
            }
            return null;
        }
        return get(select(candidates, dependency));
    }

    private Object resolveValue(String text, Dependency dependency) {
        try {
            return ConversionService.convert(environment.resolvePlaceholders(text), dependency.type);
        } catch (IllegalArgumentException e) {
            throw new BeansException("Cannot inject @Value(\"" + text + "\") into " + dependency.description
                    + ": " + e.getMessage(), e);
        }
    }

    private List<BeanDefinition> candidates(Dependency dependency) {
        var qualifier = dependency.annotations == null ? null
                : Annotations.find(dependency.annotations, Qualifier.class);
        return registry.find(dependency.type, qualifier == null ? null : qualifier.value());
    }

    private static BeanDefinition select(List<BeanDefinition> candidates, Dependency dependency) {
        if (candidates.size() == 1) {
            return candidates.getFirst();
        }
        var primary = candidates.stream().filter(candidate -> candidate.primary).toList();
        if (primary.size() == 1) {
            return primary.getFirst();
        }
        if (primary.isEmpty()) {
            for (BeanDefinition candidate : candidates) {
                if (candidate.name.equals(dependency.name)) {
                    return candidate;
                }
            }
        }
        throw new NoUniqueBeanDefinitionException("Several beans of type " + dependency.type.getTypeName()
                + " found, but a single one is required by " + dependency.description + ": "
                + candidates.stream().map(BeanDefinition::toString).collect(Collectors.joining(", "))
                + ". Use @Primary or @Qualifier to select one");
    }

    /** Collects all beans of the element type. Returns null if there is none or the type is no collection. */
    private Object resolveCollection(Dependency dependency, Class<?> raw) {
        Type elementType;
        if (raw.isArray()) {
            elementType = raw.getComponentType();
        } else if (raw == List.class || raw == Collection.class || raw == Set.class || raw == Iterable.class) {
            elementType = Types.argument(dependency.type, Iterable.class, 0);
        } else if (raw == Map.class && Types.argument(dependency.type, Map.class, 0) == String.class) {
            elementType = Types.argument(dependency.type, Map.class, 1);
        } else {
            return null;
        }
        Map<String, Object> beans = all(candidates(dependency.withType(elementType)));
        if (beans.isEmpty()) {
            return null;
        }
        if (raw.isArray()) {
            Object array = Array.newInstance(raw.getComponentType(), beans.size());
            int i = 0;
            for (Object bean : beans.values()) {
                Array.set(array, i++, bean);
            }
            return array;
        }
        return raw == Map.class ? beans
                : raw == Set.class ? new LinkedHashSet<>(beans.values()) : new ArrayList<>(beans.values());
    }

    private Map<String, Object> all(List<BeanDefinition> definitions) {
        var beans = new LinkedHashMap<String, Object>();
        for (BeanDefinition definition : definitions) {
            // A bean that delegates to all others of its type must not receive itself
            boolean self = lock.isHeldByCurrentThread() && !inCreation.isEmpty()
                    && definition.name.equals(inCreation.getLast());
            if (!self) {
                beans.put(definition.name, get(definition));
            }
        }
        return beans;
    }

    Map<String, Object> all(Type type) {
        return all(registry.find(type, null));
    }

    private final class Provider implements ObjectProvider<Object> {

        private final Dependency dependency;

        Provider(Dependency dependency) {
            this.dependency = dependency;
        }

        @Override
        public Object getObject() {
            return resolve(dependency, true);
        }

        @Override
        public Object getIfAvailable() {
            return resolve(dependency, false);
        }

        @Override
        public Stream<Object> orderedStream() {
            return all(candidates(dependency)).values().stream();
        }
    }

    /** Destroys the beans in the reverse order of their creation, so that dependencies outlive their users. */
    void destroy() {
        while (true) {
            Destruction destruction;
            lock.lock();
            try {
                destruction = destructions.poll();
            } finally {
                lock.unlock();
            }
            if (destruction == null) {
                return;
            }
            for (Callback callback : destruction.callbacks) {
                try {
                    callback.run();
                } catch (Exception e) {
                    LOG.log(System.Logger.Level.WARNING, "Cannot destroy bean '" + destruction.beanName + "'", e);
                }
            }
        }
    }
}
