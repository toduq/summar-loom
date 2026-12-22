package dev.todaka.summarloom.http.server;

/**
 * The state of one HTTP/1.1 connection, without any I/O.
 *
 * <p>Implements {@code specs/http/http1.qnt}. Methods correspond to the actions of the
 * specification and fail if the action is not enabled. Synchronized because {@link #drain()} and
 * {@link #abort()} are called by other threads.
 */
final class Http1ConnectionState {

    enum Phase { IDLE, HANDLING, CLOSED }

    enum Body {
        NO_BODY,
        /** The client waits for "100 Continue" before it sends the body. */
        AWAITING,
        UNREAD,
        CONSUMED
    }

    enum Response { NOT_STARTED, COMMITTED, COMPLETE }

    private Phase phase = Phase.IDLE;
    private Body body = Body.NO_BODY;
    private Response response = Response.NOT_STARTED;
    private boolean keepAlive = true;
    private boolean draining;

    /** A request head has arrived. Returns false if the connection was closed in the meantime. */
    synchronized boolean receive(Body newBody, boolean persistent) {
        if (phase == Phase.CLOSED) {
            return false;
        }
        require(phase == Phase.IDLE && newBody != Body.CONSUMED);
        phase = Phase.HANDLING;
        body = newBody;
        response = Response.NOT_STARTED;
        keepAlive = persistent;
        return true;
    }

    /** "100 Continue" is about to be sent. */
    synchronized void sendContinue() {
        require(phase == Phase.HANDLING && body == Body.AWAITING && response == Response.NOT_STARTED);
        body = Body.UNREAD;
    }

    /** The request body has been read to its end. */
    synchronized void consumeBody() {
        require(phase == Phase.HANDLING && body == Body.UNREAD);
        body = Body.CONSUMED;
    }

    /** The head of the final response is about to be sent. */
    synchronized void commitResponse() {
        require(phase == Phase.HANDLING && response == Response.NOT_STARTED);
        response = Response.COMMITTED;
    }

    /** The final response has been sent completely. */
    synchronized void completeResponse() {
        require(phase == Phase.HANDLING && response == Response.COMMITTED);
        response = Response.COMPLETE;
    }

    /** Ends the exchange. Returns whether the connection can carry another request. */
    synchronized boolean finishExchange() {
        require(phase == Phase.HANDLING);
        boolean reusable = keepAlive && !draining && response == Response.COMPLETE
                && (body == Body.NO_BODY || body == Body.CONSUMED);
        phase = reusable ? Phase.IDLE : Phase.CLOSED;
        return reusable;
    }

    /** Begins a graceful shutdown. Returns true if the connection was idle and must be closed now. */
    synchronized boolean drain() {
        if (phase == Phase.CLOSED || draining) {
            return false;
        }
        draining = true;
        if (phase == Phase.IDLE) {
            phase = Phase.CLOSED;
            return true;
        }
        return false;
    }

    synchronized void abort() {
        phase = Phase.CLOSED;
    }

    /** Tells whether the client should be told that the connection will be closed. */
    synchronized boolean willClose() {
        return !keepAlive || draining || body == Body.AWAITING;
    }

    synchronized Phase phase() {
        return phase;
    }

    synchronized Body body() {
        return body;
    }

    synchronized Response response() {
        return response;
    }

    synchronized boolean keepAlive() {
        return keepAlive;
    }

    synchronized boolean draining() {
        return draining;
    }

    private void require(boolean enabled) {
        if (!enabled) {
            throw new IllegalStateException("Invalid transition: phase=" + phase + ", body=" + body
                    + ", response=" + response);
        }
    }
}
