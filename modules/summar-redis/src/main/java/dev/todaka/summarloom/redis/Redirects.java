package dev.todaka.summarloom.redis;

/**
 * Decides where to send a command while a cluster changes, without any I/O. Implements
 * specs/redis/cluster.qnt. The methods that start another attempt return false if the limit is
 * reached, after which the command has failed without being run.
 */
final class Redirects {

    enum Phase { SENDING, DONE, FAILED, UNKNOWN }

    private final int limit;
    private Phase phase = Phase.SENDING;
    /** The owner of the slot as far as the client knows. */
    private RedisNode known;
    private RedisNode target;
    private boolean asking;
    private int count;

    Redirects(RedisNode known, int limit) {
        this.known = known;
        this.target = known;
        this.limit = limit;
    }

    Phase phase() {
        return phase;
    }

    RedisNode known() {
        return known;
    }

    RedisNode target() {
        return target;
    }

    /** Whether ASKING must precede the command. */
    boolean isAsking() {
        return asking;
    }

    int count() {
        return count;
    }

    private void expectSending() {
        if (phase != Phase.SENDING) {
            throw new IllegalStateException("The command is " + phase);
        }
    }

    private boolean redirect(RedisNode node, boolean withAsking) {
        expectSending();
        if (count == limit) {
            phase = Phase.FAILED;
            return false;
        }
        count++;
        target = node;
        asking = withAsking;
        return true;
    }

    /** The slot has another owner. */
    boolean moved(RedisNode owner) {
        known = owner;
        return redirect(owner, false);
    }

    /** The slot is being moved, and the other node may have the key already. Its owner stays the same. */
    boolean ask(RedisNode node) {
        return redirect(node, true);
    }

    /** The node cannot run the command at the moment. */
    boolean tryAgain() {
        return redirect(known, false);
    }

    /** The command was not run, and the client has asked the cluster for the owner again. */
    boolean restart(RedisNode owner) {
        known = owner;
        return redirect(owner, false);
    }

    void ok() {
        expectSending();
        phase = Phase.DONE;
    }

    /** The node has refused the command. */
    void refused() {
        expectSending();
        phase = Phase.FAILED;
    }

    /** The connection was lost after sending. The command must not be sent again, as it could run twice. */
    void lost() {
        expectSending();
        phase = Phase.UNKNOWN;
    }
}
