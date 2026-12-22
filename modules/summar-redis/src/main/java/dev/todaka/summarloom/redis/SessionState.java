package dev.todaka.summarloom.redis;

/** The transitions of the client side of a connection, without any I/O. Implements specs/redis/session.qnt. */
final class SessionState {

    enum Phase { CONNECTING, READY, AWAITING, CLOSED }

    /** Written by other threads only to close the connection. */
    private volatile Phase phase = Phase.CONNECTING;
    private int pending;
    private boolean watching;

    Phase phase() {
        return phase;
    }

    /** How many replies are still expected. */
    int pending() {
        return pending;
    }

    /** Whether the server may be watching keys for this connection. */
    boolean isWatching() {
        return watching;
    }

    private synchronized void move(Phase expected, Phase next) {
        if (phase != expected) {
            throw new IllegalStateException("Unexpected in phase " + phase);
        }
        phase = next;
    }

    void connected() {
        move(Phase.CONNECTING, Phase.READY);
    }

    /**
     * Commands are about to be sent.
     *
     * @param watch whether one of them is WATCH
     */
    void send(int count, boolean watch) {
        if (count < 1) {
            throw new IllegalArgumentException("Nothing to send");
        }
        move(Phase.READY, Phase.AWAITING);
        pending = count;
        watching |= watch;
    }

    void reply() {
        move(Phase.AWAITING, pending == 1 ? Phase.READY : Phase.AWAITING);
        pending--;
    }

    /** The server has confirmed that it watches no keys anymore. */
    void unwatched() {
        move(Phase.READY, Phase.READY);
        watching = false;
    }

    boolean isReusable() {
        return phase == Phase.READY && !watching;
    }

    /** Ends the connection because of an error. Returns the previous phase. */
    synchronized Phase abort() {
        Phase previous = phase;
        phase = Phase.CLOSED;
        return previous;
    }
}
