package dev.todaka.summarloom.redis;

import java.util.ArrayList;
import java.util.List;

/** The commands around a transaction, and the meaning of their replies. */
final class Transactions {

    private Transactions() {}

    static List<Command> wrap(List<Command> commands) {
        var batch = new ArrayList<Command>(commands.size() + 2);
        batch.add(Command.of("MULTI"));
        batch.addAll(commands);
        batch.add(Command.of("EXEC"));
        return batch;
    }

    /**
     * Returns the replies to the commands as a list, null if a watched key has changed, or the error
     * because of which the server has run none of the commands.
     */
    static Object result(List<Object> replies) {
        if (replies.getFirst() instanceof RedisError error) {
            // Happens only if the user lacks the permission
            throw new RedisException("Redis has refused MULTI, and therefore run the commands without a transaction: "
                    + error.message(), null);
        }
        // If a command was refused, its error tells more than that of EXEC
        for (Object reply : replies.subList(0, replies.size() - 1)) {
            if (reply instanceof RedisError) {
                return reply;
            }
        }
        return replies.getLast();
    }
}
