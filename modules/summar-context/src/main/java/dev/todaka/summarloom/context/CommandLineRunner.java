package dev.todaka.summarloom.context;

/** A bean that runs once after the application has started. */
@FunctionalInterface
public interface CommandLineRunner {
    void run(String... args) throws Exception;
}
