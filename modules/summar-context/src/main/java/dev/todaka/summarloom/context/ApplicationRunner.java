package dev.todaka.summarloom.context;

/** A bean that runs once after the application has started. */
@FunctionalInterface
public interface ApplicationRunner {
    void run(ApplicationArguments args) throws Exception;
}
