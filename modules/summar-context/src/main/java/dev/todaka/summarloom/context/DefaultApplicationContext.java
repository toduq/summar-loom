package dev.todaka.summarloom.context;

import dev.todaka.summarloom.core.Types;
import java.lang.annotation.Annotation;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

final class DefaultApplicationContext implements ApplicationContext {

    private static final System.Logger LOG = System.getLogger(DefaultApplicationContext.class.getName());

    private record Listener(BeanDefinition definition, Method method, Class<?> eventType, int order) {}

    private final StandardEnvironment environment;
    private final BeanRegistry registry;
    private final BeanFactory factory;
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile List<Listener> listeners = List.of();
    private final List<Lifecycle> started = new ArrayList<>();
    private volatile Thread shutdownHook;

    DefaultApplicationContext(StandardEnvironment environment, BeanRegistry registry) {
        this.environment = environment;
        this.registry = registry;
        this.factory = new BeanFactory(registry, environment);
        registry.registerInstance("applicationContext", ApplicationContext.class, this);
        registry.registerInstance("environment", Environment.class, environment);
    }

    /** Creates the beans and starts those with a {@link Lifecycle}. */
    void start() {
        factory.createSingletons();
        listeners = findListeners();
        var lifecycles = new ArrayList<>(factory.created(Lifecycle.class));
        lifecycles.sort(Comparator.comparingInt(Lifecycle::getPhase));
        for (Lifecycle lifecycle : lifecycles) {
            lifecycle.start();
            synchronized (started) {
                started.add(lifecycle);
            }
        }
    }

    /** Closes the context when the JVM is asked to exit. */
    void registerShutdownHook() {
        shutdownHook = new Thread(this::close, "shutdown");
        Runtime.getRuntime().addShutdownHook(shutdownHook);
    }

    <T> List<T> created(Class<T> type) {
        return factory.created(type);
    }

    private List<Listener> findListeners() {
        var found = new ArrayList<Listener>();
        for (BeanDefinition definition : registry.all()) {
            if (definition.rawType.getClassLoader() == null) {
                continue;
            }
            for (Method method : Annotations.methods(definition.rawType)) {
                if (!method.isAnnotationPresent(EventListener.class)) {
                    continue;
                }
                if (method.getParameterCount() != 1) {
                    throw new BeansException("@EventListener method " + method + " must have exactly one parameter");
                }
                var order = method.getAnnotation(Order.class);
                method.setAccessible(true);
                found.add(new Listener(definition, method, method.getParameterTypes()[0],
                        order == null ? Integer.MAX_VALUE : order.value()));
            }
        }
        found.sort(Comparator.comparingInt(Listener::order));
        return List.copyOf(found);
    }

    @Override
    public void publishEvent(Object event) {
        for (Listener listener : listeners) {
            if (!listener.eventType.isInstance(event)) {
                continue;
            }
            try {
                listener.method.invoke(factory.get(listener.definition), event);
            } catch (InvocationTargetException e) {
                switch (e.getCause()) {
                    case RuntimeException exception -> throw exception;
                    case Error error -> throw error;
                    default -> throw new IllegalStateException("Event listener " + listener.method + " failed", e.getCause());
                }
            } catch (IllegalAccessException e) {
                throw new IllegalStateException("Cannot call " + listener.method, e);
            }
        }
    }

    @Override
    public <T> T getBean(Class<T> type) {
        return type.cast(factory.get(type));
    }

    @Override
    public <T> T getBean(String name, Class<T> type) {
        Object bean = factory.get(name);
        if (!type.isInstance(bean)) {
            throw new BeansException("Bean '" + name + "' is of type " + bean.getClass().getName()
                    + " and not " + type.getName());
        }
        return type.cast(bean);
    }

    @Override
    @SuppressWarnings("unchecked") // All beans match the type
    public <T> Map<String, T> getBeansOfType(Class<T> type) {
        return (Map<String, T>) Collections.unmodifiableMap(factory.all(type));
    }

    @Override
    public List<String> getBeanNamesForAnnotation(Class<? extends Annotation> annotation) {
        return registry.all().stream()
                .filter(definition -> Annotations.isPresent(definition.rawType, annotation))
                .map(definition -> definition.name)
                .toList();
    }

    @Override
    public Class<?> getType(String name) {
        BeanDefinition definition = registry.get(name);
        if (definition == null) {
            throw new NoSuchBeanDefinitionException("No bean named '" + name + "'");
        }
        return Types.raw(definition.type);
    }

    @Override
    public boolean containsBean(String name) {
        return registry.get(name) != null;
    }

    @Override
    public StandardEnvironment getEnvironment() {
        return environment;
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        Thread hook = shutdownHook;
        if (hook != null && hook != Thread.currentThread()) {
            try {
                Runtime.getRuntime().removeShutdownHook(hook);
            } catch (IllegalStateException _) {
                // The JVM is already shutting down
            }
        }
        try {
            publishEvent(new ContextClosedEvent(this));
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "A listener failed during shutdown", e);
        }
        List<Lifecycle> running;
        synchronized (started) {
            running = List.copyOf(started).reversed();
        }
        for (Lifecycle lifecycle : running) {
            try {
                lifecycle.stop();
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.WARNING, "Cannot stop " + lifecycle, e);
            }
        }
        factory.destroy();
    }
}
