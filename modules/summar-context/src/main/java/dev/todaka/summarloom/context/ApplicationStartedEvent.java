package dev.todaka.summarloom.context;

/** Published when the application has started, before the runners are called. */
public record ApplicationStartedEvent(ApplicationContext context) {
}
