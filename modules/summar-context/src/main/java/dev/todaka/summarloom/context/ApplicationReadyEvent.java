package dev.todaka.summarloom.context;

/** Published after all runners have finished. */
public record ApplicationReadyEvent(ApplicationContext context) {
}
