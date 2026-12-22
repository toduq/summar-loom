package dev.todaka.summarloom.core;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.function.Predicate;

/**
 * The transitions of a connection pool, without any I/O or locks. Implements specs/core/pool.qnt.
 *
 * <p>Claims that find neither an idle connection nor a free slot are served in order. Methods that
 * return a claim have changed it from {@link Status#WAITING}, so its owner must be woken up.
 */
final class PoolState<C> {

    enum Status {
        WAITING,
        /** The owner must open a connection. */
        CONNECTING,
        HOLDING,
        /** Gave up, could not connect, or was refused because the pool is closed. */
        FAILED,
        DONE
    }

    static final class Claim<C> {
        private Status status;
        private C connection;

        Status status() {
            return status;
        }

        C connection() {
            return connection;
        }

        private void expect(Status expected) {
            if (status != expected) {
                throw new IllegalStateException("The claim is " + status + " and not " + expected);
            }
        }

        private void set(Status status, C connection) {
            this.status = status;
            this.connection = connection;
        }
    }

    private final int maximumSize;
    private final Deque<C> idle = new ArrayDeque<>();
    private final Deque<Claim<C>> queue = new ArrayDeque<>();
    /** The connections that are idle, held, or being opened. */
    private int size;
    private boolean closed;

    PoolState(int maximumSize) {
        this.maximumSize = maximumSize;
    }

    Claim<C> acquire() {
        if (closed) {
            throw new IllegalStateException("The pool is closed");
        }
        var claim = new Claim<C>();
        if (!idle.isEmpty()) {
            // The one used last, so that the others can reach their idle timeout
            claim.set(Status.HOLDING, idle.pop());
        } else if (size < maximumSize) {
            size++;
            claim.set(Status.CONNECTING, null);
        } else {
            claim.set(Status.WAITING, null);
            queue.add(claim);
        }
        return claim;
    }

    void opened(Claim<C> claim, C connection) {
        claim.expect(Status.CONNECTING);
        claim.set(Status.HOLDING, connection);
    }

    Claim<C> openFailed(Claim<C> claim) {
        claim.expect(Status.CONNECTING);
        claim.set(Status.FAILED, null);
        return vacate();
    }

    /** Takes back a connection without unfinished work. */
    Claim<C> release(Claim<C> claim) {
        claim.expect(Status.HOLDING);
        if (closed) {
            throw new IllegalStateException("The connection must be discarded, because the pool is closed");
        }
        C connection = claim.connection;
        claim.set(Status.DONE, null);
        Claim<C> next = queue.poll();
        if (next == null) {
            idle.push(connection);
        } else {
            next.set(Status.HOLDING, connection);
        }
        return next;
    }

    /** Gives up a connection. The caller must have closed it, because another one may be opened now. */
    Claim<C> discard(Claim<C> claim) {
        claim.expect(Status.HOLDING);
        claim.set(Status.DONE, null);
        return vacate();
    }

    /** Passes the slot of a connection to the first waiting claim. */
    private Claim<C> vacate() {
        Claim<C> next = queue.poll();
        if (next == null) {
            size--;
        } else {
            next.set(Status.CONNECTING, null);
        }
        return next;
    }

    void giveUp(Claim<C> claim) {
        claim.expect(Status.WAITING);
        queue.remove(claim);
        claim.set(Status.FAILED, null);
    }

    /** Acquires an idle connection that matches, or returns null. Nobody can be waiting for it. */
    Claim<C> acquireIdle(Predicate<C> condition) {
        for (C connection : idle) {
            if (condition.test(connection)) {
                idle.remove(connection);
                var claim = new Claim<C>();
                claim.set(Status.HOLDING, connection);
                return claim;
            }
        }
        return null;
    }

    /** Refuses all waiting claims, which are added to the list, and returns the idle connections. */
    List<C> close(List<Claim<C>> refused) {
        closed = true;
        queue.forEach(claim -> claim.set(Status.FAILED, null));
        refused.addAll(queue);
        queue.clear();
        // No connection can be opened anymore, so they may be closed later
        var connections = List.copyOf(idle);
        idle.clear();
        size -= connections.size();
        return connections;
    }

    boolean isClosed() {
        return closed;
    }

    int size() {
        return size;
    }

    int idleCount() {
        return idle.size();
    }

    int waitingCount() {
        return queue.size();
    }
}
