package dev.todaka.summarloom.context;

import static org.junit.jupiter.api.Assertions.*;

import dev.todaka.summarloom.context.sample.SampleApplication;
import dev.todaka.summarloom.context.sample.SampleApplication.*;
import dev.todaka.summarloom.context.sample.TestAutoConfiguration;
import dev.todaka.summarloom.context.sample.sub.NestedComponent;
import dev.todaka.summarloom.logging.Level;
import dev.todaka.summarloom.logging.LoggerFactory;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SummarApplicationTest {

    @BeforeEach
    void clear() {
        SampleApplication.EVENTS.clear();
    }

    @Test
    void injectsDependencies() {
        try (var context = SummarApplication.run(SampleApplication.class, "--sample.name=n")) {
            var consumer = context.getBean(Consumer.class);
            assertInstanceOf(StringCodec.class, consumer.codec);
            assertEquals(List.of(FirstPlugin.class, SecondPlugin.class),
                    consumer.plugins.stream().map(Object::getClass).toList());
            assertEquals(List.of("sampleApplication.FirstPlugin", "sampleApplication.SecondPlugin"),
                    List.copyOf(consumer.named.keySet()));
            assertEquals("other", consumer.client.name());
            assertEquals(Optional.empty(), consumer.absent);
            assertNull(consumer.absentProvider.getIfAvailable());
            assertThrows(NoSuchBeanDefinitionException.class, consumer.absentProvider::getObject);
            assertEquals(7, consumer.size);
            assertNull(consumer.missing);
            assertNotNull(consumer.greeting);
            assertNotNull(context.getBean("custom", NestedComponent.class));
            assertEquals(new Settings("n", Duration.ofSeconds(1)), context.getBean(Settings.class));
        }
    }

    @Test
    void callsBetweenBeanMethodsReturnTheSharedInstance() {
        try (var context = SummarApplication.run(SampleApplication.class, "--sample.name=n")) {
            var pool = context.getBean(Pool.class);
            assertSame(pool, context.getBean("client", Client.class).pool());
            assertSame(pool, context.getBean("otherClient", Client.class).pool());
            assertSame(pool, context.getBean(Beans.class).pool());
            assertEquals("n", context.getBean("client", Client.class).name());
            assertEquals(1, SampleApplication.EVENTS.stream().filter("create pool"::equals).count());
        }
    }

    @Test
    void applicationBeansReplaceAutoConfiguration() {
        try (var context = SummarApplication.run(SampleApplication.class)) {
            assertEquals("application", context.getBean(TestAutoConfiguration.Clock.class).name());
            assertEquals("auto", context.getBean(TestAutoConfiguration.Greeting.class).text());
        }
    }

    @Test
    void conditions() {
        try (var context = SummarApplication.run(SampleApplication.class)) {
            assertFalse(context.containsBean("special"));
            assertFalse(context.containsBean("feature"));
        }
        try (var context = SummarApplication.run(SampleApplication.class,
                "--summar.profiles.active=special", "--sample.feature=true")) {
            assertEquals("special", context.getBean(String.class));
            assertTrue(context.containsBean("feature"));
        }
    }

    @Test
    void scopesAndLaziness() {
        try (var context = SummarApplication.run(SampleApplication.class)) {
            assertNotSame(context.getBean(PrototypeBean.class), context.getBean(PrototypeBean.class));
            assertFalse(SampleApplication.EVENTS.contains("lazy"));
            assertSame(context.getBean(LazyBean.class), context.getBean(LazyBean.class));
            assertTrue(SampleApplication.EVENTS.contains("lazy"));
        }
    }

    @Test
    void lifecycle() {
        var context = SummarApplication.run(SampleApplication.class, "a", "b");
        context.close();
        context.close();
        assertEquals(List.of("create pool", "initialize", "start", "run 2", "ready", "closed", "stop", "destroy",
                "close pool"), SampleApplication.EVENTS);
    }

    static class A { A(B b) {} }

    static class B { B(A a) {} }

    @Import({A.class, B.class})
    static class Circular {}

    @Test
    void reportsCircularDependencies() {
        var e = assertThrows(BeansException.class, () -> SummarApplication.run(Circular.class));
        assertEquals("Circular dependency: summarApplicationTest.A -> summarApplicationTest.B -> summarApplicationTest.A",
                e.getMessage());
    }

    @Import(A.class)
    static class Missing {}

    @Test
    void reportsMissingBeans() {
        var e = assertThrows(NoSuchBeanDefinitionException.class, () -> SummarApplication.run(Missing.class));
        assertTrue(e.getMessage().contains("B found, required by parameter 0"), e.getMessage());
    }

    @Configuration
    static class Ambiguous {
        @Bean
        Object x() { return 1; }

        @Bean
        Long first() { return 1L; }

        @Bean
        Long second() { return 2L; }

        @Bean
        String byName(Long second) { return "got " + second; }
    }

    @Test
    void reportsAmbiguityButFallsBackToTheName() {
        try (var context = SummarApplication.run(Ambiguous.class)) {
            assertEquals("got 2", context.getBean(String.class));
            assertThrows(NoUniqueBeanDefinitionException.class, () -> context.getBean(Long.class));
        }
    }

    @Configuration
    static class Failing {
        @Bean
        Pool pool() { return new Pool(); }

        @Bean
        String broken(Pool pool) { throw new IllegalStateException("reason"); }
    }

    @Test
    void releasesBeansWhenStartupFails() {
        var e = assertThrows(BeansException.class, () -> SummarApplication.run(Failing.class));
        assertTrue(e.getMessage().contains("Failing.broken()") && e.getMessage().contains("reason"), e.getMessage());
        assertEquals(List.of("close pool"), SampleApplication.EVENTS);
    }

    @Configuration
    static final class Final {
        @Bean
        String x() { return ""; }
    }

    @Test
    void rejectsFinalConfigurationClasses() {
        assertTrue(assertThrows(BeansException.class, () -> SummarApplication.run(Final.class))
                .getMessage().contains("must not be final"));
    }

    @Test
    void configuresLogging() {
        var log = LoggerFactory.getLogger("com.example.shop.Cart");
        try (var _ = SummarApplication.run(SampleApplication.class, "--logging.level.root=warn",
                "--logging.level.com.example=debug", "--logging.structured.format.console=ecs")) {
            assertTrue(log.isEnabled(Level.DEBUG));
            assertFalse(LoggerFactory.getLogger("org.example").isEnabled(Level.INFO));
        }
        assertThrows(BindException.class,
                () -> SummarApplication.run(SampleApplication.class, "--logging.level.root=loud"));
        try (var _ = SummarApplication.run(SampleApplication.class)) {
            assertFalse(log.isEnabled(Level.DEBUG));
            assertTrue(log.isEnabled(Level.INFO));
        }
    }
}
