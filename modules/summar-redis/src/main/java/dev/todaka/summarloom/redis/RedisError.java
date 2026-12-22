package dev.todaka.summarloom.redis;

/** An error reported by the server in place of a reply. */
record RedisError(String message) {

    String code() {
        int space = message.indexOf(' ');
        return space < 0 ? message : message.substring(0, space);
    }

    /** Whether the server tells the client to try another node, or the same one later. It has not run the command. */
    boolean isRedirection() {
        return switch (code()) {
            case "MOVED", "ASK", "TRYAGAIN", "CLUSTERDOWN", "LOADING" -> true;
            default -> false;
        };
    }

    /**
     * Returns the node named by MOVED or ASK.
     *
     * @param sender the node that has sent the error, whose host applies if no other one is given
     */
    RedisNode node(RedisNode sender) {
        String[] words = message.split(" ");
        if (words.length < 3) {
            throw new RedisException("Invalid redirection: " + message, null);
        }
        return RedisNode.parse(words[2], sender.host());
    }
}
