package dev.todaka.summarloom.context;

/** Published when the application begins to shut down. */
public record ContextClosedEvent(ApplicationContext context) {
}
