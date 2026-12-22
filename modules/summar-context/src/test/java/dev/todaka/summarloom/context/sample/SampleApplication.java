package dev.todaka.summarloom.context.sample;

import dev.todaka.summarloom.context.*;
import dev.todaka.summarloom.context.sample.TestAutoConfiguration.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@SummarBootApplication
public class SampleApplication {

    public static final List<String> EVENTS = new ArrayList<>();

    public interface Codec<T> {}

    @Component
    public static class IntegerCodec implements Codec<Integer> {}

    @Component
    public static class StringCodec implements Codec<String> {}

    public interface Plugin {}

    @Component
    @Order(2)
    public static class SecondPlugin implements Plugin {}

    @Component
    @Order(1)
    public static class FirstPlugin implements Plugin {}

    @ConfigurationProperties("sample")
    public record Settings(String name, @DefaultValue("1s") Duration timeout) {}

    public static class Pool implements AutoCloseable {
        @Override
        public void close() {
            EVENTS.add("close pool");
        }
    }

    public record Client(Pool pool, String name) {}

    @Configuration
    public static class Beans {
        @Bean
        Client client(Settings settings) {
            return new Client(pool(), settings.name());
        }

        @Bean
        Client otherClient() {
            return new Client(pool(), "other");
        }

        @Bean
        public Pool pool() {
            EVENTS.add("create pool");
            return new Pool();
        }

        @Bean
        Clock clock() {
            return new Clock("application");
        }

        @Bean
        @Profile("special")
        String special() {
            return "special";
        }

        @Bean
        @ConditionalOnProperty("sample.feature")
        Integer feature() {
            return 1;
        }
    }

    @Service
    public static class Consumer implements Lifecycle {
        public final Codec<String> codec;
        public final List<Plugin> plugins;
        public final Map<String, Plugin> named;
        public final Client client;
        public final Optional<Thread> absent;
        public final ObjectProvider<Thread> absentProvider;
        public final int size;
        @Autowired
        public Pool pool;
        @Autowired(required = false)
        public Thread missing;
        public TestAutoConfiguration.Greeting greeting;

        Consumer(Codec<String> codec, List<Plugin> plugins, Map<String, Plugin> named,
                @Qualifier("otherClient") Client client, Optional<Thread> absent,
                ObjectProvider<Thread> absentProvider, @Value("${sample.size:7}") int size) {
            this.codec = codec;
            this.plugins = plugins;
            this.named = named;
            this.client = client;
            this.absent = absent;
            this.absentProvider = absentProvider;
            this.size = size;
        }

        @Autowired
        void setGreeting(TestAutoConfiguration.Greeting greeting) {
            this.greeting = greeting;
        }

        @PostConstruct
        private void initialize() {
            EVENTS.add("initialize");
        }

        @PreDestroy
        void destroy() {
            EVENTS.add("destroy");
        }

        @Override
        public void start() {
            EVENTS.add("start");
        }

        @Override
        public void stop() {
            EVENTS.add("stop");
        }

        @EventListener
        void on(ApplicationReadyEvent event) {
            EVENTS.add("ready");
        }

        @EventListener
        void on(ContextClosedEvent event) {
            EVENTS.add("closed");
        }
    }

    @Component
    public static class Runner implements CommandLineRunner {
        @Override
        public void run(String... args) {
            EVENTS.add("run " + args.length);
        }
    }

    @Component
    @Lazy
    public static class LazyBean {
        LazyBean() {
            EVENTS.add("lazy");
        }
    }

    @Component
    @Scope(Scope.PROTOTYPE)
    public static class PrototypeBean {}
}
