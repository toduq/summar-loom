package dev.todaka.summarloom.redis;

/** Receives published messages. */
@FunctionalInterface
public interface MessageListener {
    void onMessage(Message message);
}
