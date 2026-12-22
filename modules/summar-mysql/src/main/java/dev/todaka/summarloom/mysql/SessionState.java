package dev.todaka.summarloom.mysql;

/** The transitions of the client side of a session, without any I/O. Implements specs/mysql/session.qnt. */
final class SessionState {

    enum TlsMode { DISABLED, PREFERRED, REQUIRED }

    enum Phase { GREETING, HANDSHAKE, AUTHENTICATING, READY, AWAITING, COLUMNS, ROWS, CLOSED }

    private final TlsMode tlsMode;
    /** Written by other threads only to close the session. */
    private volatile Phase phase = Phase.GREETING;
    private boolean tls;
    private boolean inTransaction;

    SessionState(TlsMode tlsMode) {
        this.tlsMode = tlsMode;
    }

    Phase phase() {
        return phase;
    }

    boolean isTls() {
        return tls;
    }

    /** Whether a transaction may be open. After errors, it may have ended without the client knowing. */
    boolean isInTransaction() {
        return inTransaction;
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

    /** Processes the first packet. Returns false if the session was closed, because TLS is required. */
    boolean greeting(boolean serverSupportsTls) {
        Phase next = tlsMode == TlsMode.REQUIRED && !serverSupportsTls ? Phase.CLOSED
                : tlsMode != TlsMode.DISABLED && serverSupportsTls ? Phase.HANDSHAKE
                : Phase.AUTHENTICATING;
        move(next, Phase.GREETING);
        return next != Phase.CLOSED;
    }

    void tlsEstablished() {
        move(Phase.AUTHENTICATING, Phase.HANDSHAKE);
        tls = true;
    }

    /** The server asks for the password itself. Returns false if the session was closed to protect it. */
    boolean passwordRequested() {
        move(tls ? Phase.AUTHENTICATING : Phase.CLOSED, Phase.AUTHENTICATING);
        return tls;
    }

    void authenticated() {
        move(Phase.READY, Phase.AUTHENTICATING);
    }

    /** A command that the server answers is about to be sent. */
    void send() {
        move(Phase.AWAITING, Phase.READY);
    }

    void ok(boolean transaction) {
        move(Phase.READY, Phase.AWAITING, Phase.ROWS);
        inTransaction = transaction;
    }

    void error() {
        move(Phase.READY, Phase.AWAITING, Phase.ROWS);
    }

    /** The response to a prepared statement was read completely. */
    void prepared() {
        move(Phase.READY, Phase.AWAITING);
    }

    void resultSet() {
        move(Phase.COLUMNS, Phase.AWAITING);
    }

    void columnsRead() {
        move(Phase.ROWS, Phase.COLUMNS);
    }

    boolean isReusable() {
        return phase == Phase.READY && !inTransaction;
    }

    /** Ends the session because of an error. Returns the previous phase. */
    synchronized Phase abort() {
        Phase previous = phase;
        phase = Phase.CLOSED;
        return previous;
    }
}
