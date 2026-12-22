package dev.todaka.summarloom.context;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MethodInterceptorTest {

    @Retention(RetentionPolicy.RUNTIME)
    @interface Traced {}

    static class Log {
        final List<String> entries = new ArrayList<>();
    }

    abstract static class Tracer implements MethodInterceptor {
        private final Log log;

        Tracer(Log log) {
            this.log = log;
        }

        @Override
        public boolean matches(Class<?> beanType, Method method) {
            return method.isAnnotationPresent(Traced.class);
        }

        @Override
        public Object invoke(Invocation invocation) throws Throwable {
            String name = getClass().getSimpleName() + ":" + invocation.getMethod().getName();
            log.entries.add(name);
            try {
                return invocation.proceed();
            } finally {
                log.entries.add("/" + name);
            }
        }
    }

    @Order(2)
    static class Inner extends Tracer {
        Inner(Log log) {
            super(log);
        }
    }

    @Order(1)
    static class Outer extends Tracer {
        Outer(Log log) {
            super(log);
        }
    }

    static class Target {
        private final Log log;
        boolean initialized;

        Target(Log log) {
            this.log = log;
            outer();
        }

        @PostConstruct
        @Traced
        void init() {
            initialized = true;
        }

        @Traced
        protected long sum(int a, long b, double c, boolean d, String e, char[] f) {
            return a + b + (long) c + (d ? 1 : 0) + e.length() + f.length;
        }

        void outer() {
            nothing();
        }

        @Traced
        void nothing() {}

        @Traced
        String fail() throws IOException {
            throw new IOException("checked");
        }
    }

    static final class FinalTarget {
        @Traced
        void run() {}
    }

    static class PrivateTarget {
        @Traced
        private void run() {}
    }

    static class Factory {
        @Bean
        Target target(Log log) {
            return new Target(log);
        }
    }

    private static ApplicationContext run(Class<?>... types) {
        return run(List.of(types));
    }

    private static ApplicationContext run(List<Class<?>> types) {
        var environment = new StandardEnvironment(
                MethodInterceptorTest.class.getClassLoader(), List.of(), Map.of(), Path.of(""), Map.of());
        var registry = new BeanRegistry(environment);
        var context = new DefaultApplicationContext(environment, registry);
        registry.registerApplication(types);
        context.start();
        return context;
    }

    @Test
    void runsInterceptorsAroundMethods() throws Exception {
        try (var context = run(Target.class, Inner.class, Outer.class, Log.class)) {
            var log = context.getBean(Log.class).entries;
            var target = context.getBean(Target.class);
            assertTrue(target.initialized);
            // Not the call from the constructor, which happens before the bean is complete
            assertEquals(List.of("Outer:init", "Inner:init", "/Inner:init", "/Outer:init"), log);
            log.clear();
            assertEquals(1 + 2 + 3 + 1 + 2 + 1, target.sum(1, 2, 3.5, true, "ab", new char[1]));
            assertEquals(List.of("Outer:sum", "Inner:sum", "/Inner:sum", "/Outer:sum"), log);
            log.clear();
            target.outer();
            assertEquals(4, log.size());
            assertEquals("checked", assertThrows(IOException.class, target::fail).getMessage());
        }
    }

    @Test
    void failsIfMethodsCannotBeIntercepted() {
        for (Class<?> type : List.of(FinalTarget.class, PrivateTarget.class, Factory.class)) {
            var e = assertThrows(BeansException.class, () -> run(type, Outer.class, Log.class));
            assertTrue(e.getMessage().contains("intercepted"), e.getMessage());
        }
    }
}
