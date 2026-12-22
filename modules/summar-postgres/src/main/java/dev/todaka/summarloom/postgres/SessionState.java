package dev.todaka.summarloom.postgres;

/** The transitions of the client side of a session, without any I/O. Implements specs/postgres/session.qnt. */
final class SessionState {

    enum TlsMode { DISABLED, PREFERRED, REQUIRED }

    enum Phase {
        /** Asked for TLS. */
        REQUESTING,
        HANDSHAKE,
        AUTHENTICATING,
        /** Accepted, but not ready yet. */
        STARTING,
        READY,
        /** Waiting for the result of a request. */
        AWAITING,
        ROWS,
        /** The result is complete, and the server will report the state of the transaction next. */
        FINISHING,
        CLOSED
    }

    enum Transaction {
        IDLE,
        ACTIVE,
        /** An error occurred. The server refuses everything until the end of the transaction. */
        FAILED
    }

    private enum Scram { NOT_STARTED, RUNNING, VERIFIED }

    private final TlsMode tlsMode;
    /** Written by other threads only to close the session. */
    private volatile Phase phase;
    private boolean tls;
    private Scram scram = Scram.NOT_STARTED;
    private Transaction transaction = Transaction.IDLE;
    private boolean committing;

    SessionState(TlsMode tlsMode) {
        this.tlsMode = tlsMode;
        this.phase = tlsMode == TlsMode.DISABLED ? Phase.AUTHENTICATING : Phase.REQUESTING;
    }

    Phase phase() {
        return phase;
    }

    boolean isTls() {
        return tls;
    }

    Transaction transaction() {
        return transaction;
    }

    private synchronized void move(Phase next, Phase... expected) {
        for (Phase allowed : expected) {
            if (phase == allowed) {
                phase = next;
                return;
            }
        }
        throw new IllegalStateException("Unexpected in phase " + phase);
    }

    /** Returns false if the session was closed, because TLS is required but not supported. */
    boolean tlsAnswer(boolean supported) {
        Phase next = supported ? Phase.HANDSHAKE
                : tlsMode == TlsMode.REQUIRED ? Phase.CLOSED : Phase.AUTHENTICATING;
        move(next, Phase.REQUESTING);
        return next != Phase.CLOSED;
    }

    void tlsEstablished() {
        move(Phase.AUTHENTICATING, Phase.HANDSHAKE);
        tls = true;
    }

    /** The server asks for the password itself. Returns false if the session was closed to protect it. */
    boolean passwordRequested() {
        boolean allowed = tls && scram == Scram.NOT_STARTED;
        move(allowed ? Phase.AUTHENTICATING : Phase.CLOSED, Phase.AUTHENTICATING);
        return allowed;
    }

    void scramStarted() {
        moveScram(Scram.NOT_STARTED, Scram.RUNNING);
    }

    /** The server has proved that it knows the password. */
    void scramVerified() {
        moveScram(Scram.RUNNING, Scram.VERIFIED);
    }

    private void moveScram(Scram expected, Scram next) {
        if (scram != expected) {
            throw new IllegalStateException("Unexpected SCRAM message");
        }
        move(Phase.AUTHENTICATING, Phase.AUTHENTICATING);
        scram = next;
    }

    /** Returns false if the session was closed, because the server has not proved its identity. */
    boolean accepted() {
        Phase next = scram == Scram.RUNNING ? Phase.CLOSED : Phase.STARTING;
        move(next, Phase.AUTHENTICATING);
        return next != Phase.CLOSED;
    }

    /**
     * A request is about to be sent.
     *
     * @param commit whether it commits the transaction, which must be active and not failed
     */
    void send(boolean commit) {
        if (commit && transaction != Transaction.ACTIVE) {
            throw new IllegalStateException("There is nothing to commit");
        }
        move(Phase.AWAITING, Phase.READY);
        committing = commit;
    }

    void rows() {
        if (committing) {
            throw new IllegalStateException("Unexpected rows");
        }
        move(Phase.ROWS, Phase.AWAITING);
    }

    /** The request has succeeded or failed. */
    void completed() {
        move(Phase.FINISHING, Phase.AWAITING, Phase.ROWS);
    }

    void ready(Transaction transaction) {
        move(Phase.READY, Phase.STARTING, Phase.FINISHING);
        this.transaction = transaction;
        committing = false;
    }

    boolean isReusable() {
        return phase == Phase.READY && transaction == Transaction.IDLE;
    }

    /** Ends the session because of an error. Returns the previous phase. */
    synchronized Phase abort() {
        Phase previous = phase;
        phase = Phase.CLOSED;
        return previous;
    }
}
