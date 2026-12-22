package dev.todaka.summarloom.context;

/** A bean that is started once all beans exist, and stopped before any of them is destroyed. */
public interface Lifecycle {

    void start();

    void stop();

    /** Beans with lower phases are started first and stopped last. */
    default int getPhase() {
        return 0;
    }
}
