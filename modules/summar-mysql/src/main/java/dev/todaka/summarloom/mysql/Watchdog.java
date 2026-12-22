package dev.todaka.summarloom.mysql;

import dev.todaka.summarloom.core.SocketConnection;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Closes connections whose writes are blocked, because the JDK has no timeout for them. */
final class Watchdog {

    private static final Duration INTERVAL = Duration.ofSeconds(1);

    private static final Set<SocketConnection> CONNECTIONS = ConcurrentHashMap.newKeySet();

    static {
        Thread.ofVirtual().name("mysql-watchdog").start(Watchdog::watch);
    }

    private Watchdog() {}

    static void add(SocketConnection connection) {
        CONNECTIONS.add(connection);
    }

    static void remove(SocketConnection connection) {
        CONNECTIONS.remove(connection);
    }

    private static void watch() {
        while (true) {
            try {
                Thread.sleep(INTERVAL);
            } catch (InterruptedException _) {
                // Nobody has a reason to interrupt this thread
            }
            CONNECTIONS.forEach(SocketConnection::abortIfOverdue);
        }
    }
}
