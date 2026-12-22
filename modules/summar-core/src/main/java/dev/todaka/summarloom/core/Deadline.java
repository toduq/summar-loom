package dev.todaka.summarloom.core;

import java.time.Duration;

/** A point in time by which an operation must finish. */
public final class Deadline {

    private final long nanoTime;

    private Deadline(long nanoTime) {
        this.nanoTime = nanoTime;
    }

    public static Deadline after(Duration duration) {
        return new Deadline(System.nanoTime() + duration.toNanos());
    }

    public Duration remaining() {
        return Duration.ofNanos(Math.max(0, nanoTime - System.nanoTime()));
    }

    public boolean isExpired() {
        return nanoTime - System.nanoTime() <= 0;
    }
}
