package dev.todaka.summarloom.redis;

/** The address of a server. */
public record RedisNode(String host, int port) {

    /** Parses an address such as {@code localhost:6379} or {@code [::1]:6379}. */
    public static RedisNode parse(String text) {
        return parse(text, null);
    }

    /** @param defaultHost the host if the text does not contain one, which servers write as nothing or "?" */
    static RedisNode parse(String text, String defaultHost) {
        int colon = text.lastIndexOf(':');
        String host = colon < 0 ? "" : text.substring(0, colon);
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        if (host.isEmpty() || host.equals("?")) {
            host = defaultHost;
        }
        try {
            int port = Integer.parseInt(text.substring(colon + 1));
            if (host != null && port > 0 && port < 65536) {
                return new RedisNode(host, port);
            }
        } catch (NumberFormatException _) {
            // Handled below
        }
        throw new IllegalArgumentException("Invalid address of a Redis node: '" + text + "'. Expected host:port");
    }

    @Override
    public String toString() {
        return host + ":" + port;
    }
}
