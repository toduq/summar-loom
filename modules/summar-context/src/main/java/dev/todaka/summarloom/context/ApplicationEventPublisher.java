package dev.todaka.summarloom.context;

/** Publishes events to {@link EventListener} methods. Can be injected into any bean. */
@FunctionalInterface
public interface ApplicationEventPublisher {

    /** Calls the matching listeners one after the other in the current thread. */
    void publishEvent(Object event);
}
