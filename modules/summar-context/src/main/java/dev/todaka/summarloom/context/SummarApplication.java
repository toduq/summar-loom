package dev.todaka.summarloom.context;

import dev.todaka.summarloom.logging.Level;
import dev.todaka.summarloom.logging.LogFormat;
import dev.todaka.summarloom.logging.LoggingSystem;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;

/**
 * Starts an application.
 *
 * <pre>{@code
 * @SummarBootApplication
 * public class Application {
 *     public static void main(String[] args) {
 *         SummarApplication.run(Application.class, args);
 *     }
 * }
 * }</pre>
 */
public final class SummarApplication {

    /** @param level the levels of loggers by name, or null */
    record LoggingProperties(Map<String, Level> level) {}

    private final Class<?> primarySource;
    private Map<String, String> defaultProperties = Map.of();

    public SummarApplication(Class<?> primarySource) {
        this.primarySource = primarySource;
    }

    /** Sets properties that apply unless they are configured elsewhere. */
    public SummarApplication setDefaultProperties(Map<String, String> properties) {
        this.defaultProperties = Map.copyOf(properties);
        return this;
    }

    public static ApplicationContext run(Class<?> primarySource, String... args) {
        return new SummarApplication(primarySource).run(args);
    }

    /** Creates the beans, starts the application, and calls the runners. */
    public ApplicationContext run(String... args) {
        long start = System.nanoTime();
        var environment = new StandardEnvironment(classLoader(), List.of(args), System.getenv(), Path.of(""),
                defaultProperties);
        configureLogging(environment);
        System.Logger log = System.getLogger(primarySource.getName());
        if (!environment.getActiveProfiles().isEmpty()) {
            log.log(System.Logger.Level.INFO, "Active profiles: " + String.join(", ", environment.getActiveProfiles()));
        }
        var registry = new BeanRegistry(environment);
        var context = new DefaultApplicationContext(environment, registry);
        var arguments = new ApplicationArguments(List.of(args));
        registry.registerInstance("applicationArguments", ApplicationArguments.class, arguments);
        try {
            registerBeans(registry);
            context.registerShutdownHook();
            context.start();
            log.log(System.Logger.Level.INFO, "Started %s in %.3f seconds"
                    .formatted(primarySource.getSimpleName(), (System.nanoTime() - start) / 1e9));
            context.publishEvent(new ApplicationStartedEvent(context));
            for (ApplicationRunner runner : context.created(ApplicationRunner.class)) {
                runner.run(arguments);
            }
            for (CommandLineRunner runner : context.created(CommandLineRunner.class)) {
                runner.run(args);
            }
            context.publishEvent(new ApplicationReadyEvent(context));
            return context;
        } catch (Throwable e) {
            context.close();
            switch (e) {
                case RuntimeException exception -> throw exception;
                case Error error -> throw error;
                default -> throw new IllegalStateException("The application failed to start", e);
            }
        }
    }

    private static void configureLogging(StandardEnvironment environment) {
        var levels = environment.binder().bind("logging", LoggingProperties.class).level();
        var format = environment.getProperty("logging.structured.format.console", LogFormat.class, LogFormat.TEXT);
        LoggingSystem.configure(levels == null ? Map.of() : levels, format);
    }

    private ClassLoader classLoader() {
        return primarySource.getClassLoader();
    }

    private void registerBeans(BeanRegistry registry) {
        var application = Annotations.find(primarySource, SummarBootApplication.class);
        var types = new LinkedHashSet<Class<?>>(List.of(primarySource));
        if (application != null) {
            var packages = List.of(application.scanBasePackages());
            if (packages.isEmpty()) {
                packages = List.of(primarySource.getPackageName());
            }
            var scanner = new ClassScanner(classLoader());
            for (String basePackage : packages) {
                if (basePackage.isEmpty()) {
                    throw new BeansException(primarySource.getName()
                            + " must be in a named package, because its package is scanned for beans");
                }
                types.addAll(scanner.scan(basePackage));
            }
        }
        registry.registerApplication(types);

        var autoConfigurations = new ArrayList<Class<?>>();
        for (AutoConfiguration library : ServiceLoader.load(AutoConfiguration.class, classLoader())) {
            autoConfigurations.addAll(library.configurations());
        }
        autoConfigurations.removeAll(application == null ? Set.of() : Set.of(application.exclude()));
        registry.registerAutoConfigurations(autoConfigurations);
    }
}
