package dev.todaka.summarloom.redis;

import dev.todaka.summarloom.core.Deadline;
import java.io.IOException;
import java.time.Duration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Subscribes to topics and passes the messages to listeners, one after another in the order of their
 * arrival. Connects again if the connection is lost. Messages published in the meantime are lost,
 * because Redis does not store them.
 */
public final class RedisMessageListenerContainer implements AutoCloseable {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    /** How long to wait for a message before asking whether the connection still works. */
    private static final Duration IDLE_TIMEOUT = Duration.ofSeconds(15);
    private static final Duration FIRST_DELAY = Duration.ofMillis(100);
    private static final Duration MAX_DELAY = Duration.ofSeconds(5);

    private static final System.Logger LOG = System.getLogger(RedisMessageListenerContainer.class.getName());

    private final CommandExecutor executor;
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition changed = lock.newCondition();
    // Guarded by the lock
    private final Map<Topic, List<MessageListener>> listeners = new LinkedHashMap<>();
    /** The topics that the server has confirmed. */
    private final Set<Topic> active = new HashSet<>();
    private RedisConnection connection;
    private Thread thread;
    private boolean closed;

    public RedisMessageListenerContainer(RedisConnectionFactory factory) {
        this.executor = factory.executor();
    }

    /**
     * Adds a listener. Returns when it receives messages, or after some seconds if there is no
     * connection. It will then receive messages as soon as there is one.
     */
    public void addMessageListener(MessageListener listener, Topic topic) {
        lock.lock();
        try {
            if (closed) {
                throw new IllegalStateException("The container is closed");
            }
            var existing = listeners.get(topic);
            if (existing != null) {
                existing.add(listener);
            } else {
                listeners.put(topic, new CopyOnWriteArrayList<>(List.of(listener)));
                send("SUBSCRIBE", topic);
            }
            if (thread == null) {
                thread = Thread.ofVirtual().name("redis-subscriber").start(this::run);
            }
            // The thread that receives messages cannot wait for the confirmation
            Deadline deadline = Deadline.after(CONNECT_TIMEOUT);
            while (Thread.currentThread() != thread && !active.contains(topic) && listeners.containsKey(topic) && !closed) {
                if (deadline.isExpired()) {
                    LOG.log(System.Logger.Level.WARNING, "Not subscribed to '" + topic.getTopic()
                            + "' yet, because there is no connection to Redis");
                    return;
                }
                changed.awaitNanos(deadline.remaining().toNanos());
            }
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        } finally {
            lock.unlock();
        }
    }

    public void addMessageListener(MessageListener listener, List<? extends Topic> topics) {
        topics.forEach(topic -> addMessageListener(listener, topic));
    }

    /** Removes the listener from the topic. */
    public void removeMessageListener(MessageListener listener, Topic topic) {
        lock.lock();
        try {
            var existing = listeners.get(topic);
            if (existing != null && existing.remove(listener) && existing.isEmpty()) {
                listeners.remove(topic);
                active.remove(topic);
                send("UNSUBSCRIBE", topic);
            }
        } finally {
            lock.unlock();
        }
    }

    /** Removes the listener from all topics. */
    public void removeMessageListener(MessageListener listener) {
        lock.lock();
        try {
            List.copyOf(listeners.keySet()).forEach(topic -> removeMessageListener(listener, topic));
        } finally {
            lock.unlock();
        }
    }

    /** Changes a subscription if there is a connection. Otherwise, this happens after connecting. */
    private void send(String name, Topic topic) {
        if (connection != null) {
            try {
                connection.send(Command.of((topic instanceof PatternTopic ? "P" : "") + name).arg(topic.getTopic()));
            } catch (IOException _) {
                // Wakes up the thread, which connects again
                connection.close();
            }
        }
    }

    private void run() {
        long delay = FIRST_DELAY.toMillis();
        while (true) {
            RedisConnection opened = null;
            try {
                opened = executor.openSubscriber(CONNECT_TIMEOUT);
                if (!start(opened)) {
                    return;
                }
                delay = FIRST_DELAY.toMillis();
                receive(opened);
            } catch (IOException | RuntimeException e) {
                if (!stop()) {
                    return;
                }
                LOG.log(System.Logger.Level.WARNING, "The subscription to Redis is interrupted: " + e.getMessage());
            } finally {
                if (opened != null) {
                    opened.close();
                }
            }
            try {
                Thread.sleep(delay);
            } catch (InterruptedException _) {
                return;
            }
            delay = Math.min(delay * 2, MAX_DELAY.toMillis());
        }
    }

    private boolean start(RedisConnection opened) {
        lock.lock();
        try {
            if (closed) {
                return false;
            }
            connection = opened;
            listeners.keySet().forEach(topic -> send("SUBSCRIBE", topic));
            return true;
        } finally {
            lock.unlock();
        }
    }

    /** Returns whether to connect again. */
    private boolean stop() {
        lock.lock();
        try {
            connection = null;
            active.clear();
            return !closed;
        } finally {
            lock.unlock();
        }
    }

    private void receive(RedisConnection opened) throws IOException {
        boolean asked = false;
        while (true) {
            var push = opened.receive(IDLE_TIMEOUT);
            if (push != null) {
                asked = false;
                process(push.elements());
            } else if (asked) {
                throw new IOException("The server does not respond");
            } else {
                asked = true;
                opened.send(Command.of("PING"));
            }
        }
    }

    private void process(List<Object> elements) {
        try {
            switch (Replies.toText(elements.getFirst())) {
                case "subscribe" -> confirm(ChannelTopic.of(Replies.toText(elements.get(1))));
                case "psubscribe" -> confirm(PatternTopic.of(Replies.toText(elements.get(1))));
                case "message" -> deliver(ChannelTopic.of(Replies.toText(elements.get(1))),
                        new Message(Replies.toText(elements.get(1)), (byte[]) elements.get(2)));
                case "pmessage" -> deliver(PatternTopic.of(Replies.toText(elements.get(1))),
                        new Message(Replies.toText(elements.get(2)), (byte[]) elements.get(3)));
                default -> { }
            }
        } catch (ClassCastException | IndexOutOfBoundsException e) {
            throw new RedisException("Unexpected message from the server", e);
        }
    }

    private void confirm(Topic topic) {
        lock.lock();
        try {
            if (listeners.containsKey(topic)) {
                active.add(topic);
                changed.signalAll();
            }
        } finally {
            lock.unlock();
        }
    }

    private void deliver(Topic topic, Message message) {
        List<MessageListener> receivers;
        lock.lock();
        try {
            receivers = listeners.getOrDefault(topic, List.of());
        } finally {
            lock.unlock();
        }
        for (MessageListener receiver : receivers) {
            try {
                receiver.onMessage(message);
            } catch (Exception e) {
                LOG.log(System.Logger.Level.ERROR, "A listener has failed for a message on " + message.getChannel(), e);
            }
        }
    }

    @Override
    public void close() {
        lock.lock();
        try {
            closed = true;
            changed.signalAll();
            if (connection != null) {
                connection.close();
            }
        } finally {
            lock.unlock();
        }
    }
}
