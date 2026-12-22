package dev.todaka.summarloom.sql;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Splits the URL of a database for its driver, such as {@code jdbc:mysql://host:3306/name?key=value}.
 * Parameters that the driver does not take are errors, because ignoring them could, for example, turn
 * off a security feature that was thought to be on. Messages never contain the URL.
 */
public final class DatabaseUrl {

    private final String kind;
    private final String host;
    private final int port;
    private final String database;
    private final Map<String, String> parameters = new HashMap<>();
    private final TreeSet<String> supported = new TreeSet<>();

    /**
     * Parses a URL.
     *
     * @param kind the name of the database, for messages
     * @param prefixes the possible beginnings, one of which the URL must have
     */
    public DatabaseUrl(String kind, String url, List<String> prefixes, int defaultPort) {
        this.kind = kind;
        String rest = url.substring(prefixes.stream().filter(url::startsWith).findFirst().orElseThrow().length());
        int query = rest.indexOf('?');
        String location = query < 0 ? rest : rest.substring(0, query);
        if (query >= 0) {
            parseParameters(rest.substring(query + 1));
        }
        int slash = location.indexOf('/');
        String authority = slash < 0 ? location : location.substring(0, slash);
        database = slash < 0 ? "" : decode(location.substring(slash + 1));
        if (authority.contains("@")) {
            throw invalid("credentials belong into the username and password properties");
        }
        if (authority.contains(",") || authority.contains("(")) {
            throw invalid("only a single host is supported");
        }
        String name = authority;
        int number = defaultPort;
        int colon = authority.lastIndexOf(':');
        if (colon > authority.lastIndexOf(']')) {
            name = authority.substring(0, colon);
            number = parseNumber("the port", authority.substring(colon + 1), 65535);
        }
        if (name.startsWith("[") && name.endsWith("]")) {
            name = name.substring(1, name.length() - 1);
        }
        host = name.isEmpty() ? "localhost" : name;
        port = number;
    }

    private void parseParameters(String query) {
        for (String part : query.split("&")) {
            int equals = part.indexOf('=');
            if (equals > 0) {
                parameters.put(decode(part.substring(0, equals)), decode(part.substring(equals + 1)));
            } else if (!part.isEmpty()) {
                throw invalid("parameter without a value");
            }
        }
    }

    private String decode(String text) {
        try {
            return URLDecoder.decode(text.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException _) {
            throw invalid("malformed percent encoding");
        }
    }

    public String host() {
        return host;
    }

    public int port() {
        return port;
    }

    /** Returns the name of the database, or an empty string. */
    public String database() {
        return database;
    }

    /** Returns the value of a parameter, or null. */
    public String take(String name) {
        supported.add(name);
        return parameters.remove(name);
    }

    /** Returns the preferred value if it is not null, or else the parameter, or else an empty string. */
    public String takeCredential(String name, String preferred) {
        String value = parameters.remove(name);
        return preferred != null ? preferred : value == null ? "" : value;
    }

    public boolean takeFlag(String name) {
        return switch (take(name)) {
            case "true" -> true;
            case "false" -> false;
            case null -> false;
            default -> throw invalid(name + " must be true or false");
        };
    }

    /** Returns a number from 1 to the maximum. */
    public int takeNumber(String name, int maximum, int defaultValue) {
        String text = take(name);
        return text == null ? defaultValue : parseNumber(name, text, maximum);
    }

    /** Returns a number of the unit as a duration. */
    public Duration takeDuration(String name, ChronoUnit unit, Duration defaultValue) {
        String text = take(name);
        return text == null ? defaultValue : Duration.of(parseNumber(name, text, 1_000_000_000), unit);
    }

    /** Fails if there are parameters that were not taken. */
    public void finish() {
        if (!parameters.isEmpty()) {
            throw invalid("unknown parameters " + new TreeSet<>(parameters.keySet()) + ". Supported are " + supported);
        }
    }

    private int parseNumber(String name, String text, int maximum) {
        try {
            int number = Integer.parseInt(text);
            if (number > 0 && number <= maximum) {
                return number;
            }
        } catch (NumberFormatException _) {
            // Handled below
        }
        throw invalid(name + " must be a number from 1 to " + maximum);
    }

    /** Creates an exception for the caller to throw. */
    public IllegalArgumentException invalid(String reason) {
        return new IllegalArgumentException("Invalid " + kind + " URL: " + reason);
    }
}
