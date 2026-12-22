package dev.todaka.summarloom.mysql;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

/**
 * The settings in a URL.
 *
 * @param sslMode null to verify the server, except that local servers are not required to support TLS
 * @param allowPublicKeyRetrieval whether to accept the key for encrypting the password from the server
 *         itself if TLS is not used. An attacker in between could replace it
 * @param useAffectedRows whether updates count only the rows that were changed, and not all matching ones
 * @param maxAllowedPacket the maximum size of a row
 */
record MySqlOptions(String host, int port, String database, String username, String password, SslMode sslMode,
        Trust trust, boolean allowPublicKeyRetrieval, boolean useAffectedRows, Duration connectTimeout,
        Duration socketTimeout, int maxAllowedPacket) {

    /** Where the trusted certificates are. The type is that of a key store, or PEM. */
    record Trust(String location, String type, String password) {}

    private static final List<String> PREFIXES = List.of("jdbc:mysql://", "mysql://");
    private static final int DEFAULT_PORT = 3306;
    private static final int DEFAULT_MAX_PACKET = 64 * 1024 * 1024;

    static boolean acceptsUrl(String url) {
        return PREFIXES.stream().anyMatch(url::startsWith);
    }

    static MySqlOptions parse(String url, String username, String password) {
        String rest = url.substring(PREFIXES.stream().filter(url::startsWith).findFirst().orElseThrow().length());
        int query = rest.indexOf('?');
        String location = query < 0 ? rest : rest.substring(0, query);
        var parameters = query < 0 ? new HashMap<String, String>() : parseParameters(rest.substring(query + 1));

        int slash = location.indexOf('/');
        String authority = slash < 0 ? location : location.substring(0, slash);
        String database = slash < 0 ? "" : decode(location.substring(slash + 1));
        if (authority.contains("@")) {
            throw invalid("credentials belong into the username and password properties");
        }
        if (authority.contains(",") || authority.contains("(")) {
            throw invalid("only a single host is supported");
        }
        String host = authority;
        int port = DEFAULT_PORT;
        int colon = authority.lastIndexOf(':');
        if (colon > authority.lastIndexOf(']')) {
            host = authority.substring(0, colon);
            port = number("the port", authority.substring(colon + 1), 65535);
        }
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        String sslMode = parameters.remove("sslMode");
        String trust = parameters.remove("trustCertificateKeyStoreUrl");
        String trustType = parameters.remove("trustCertificateKeyStoreType");
        String trustPassword = parameters.remove("trustCertificateKeyStorePassword");
        String user = parameters.remove("user");
        String secret = parameters.remove("password");
        var options = new MySqlOptions(host.isEmpty() ? "localhost" : host, port, database,
                username != null ? username : user == null ? "" : user,
                password != null ? password : secret == null ? "" : secret,
                sslMode == null ? null : sslMode(sslMode),
                trust == null ? null : new Trust(trust, trustType == null ? "PKCS12" : trustType, trustPassword),
                flag("allowPublicKeyRetrieval", parameters.remove("allowPublicKeyRetrieval")),
                flag("useAffectedRows", parameters.remove("useAffectedRows")),
                millis("connectTimeout", parameters.remove("connectTimeout"), Duration.ofSeconds(10)),
                millis("socketTimeout", parameters.remove("socketTimeout"), Duration.ofMinutes(5)),
                parameters.containsKey("maxAllowedPacket") ? number("maxAllowedPacket",
                        parameters.remove("maxAllowedPacket"), 1 << 30) : DEFAULT_MAX_PACKET);
        if (!parameters.isEmpty()) {
            // Ignoring them could, for example, turn off a security feature that was thought to be on
            throw invalid("unknown parameters " + new TreeSet<>(parameters.keySet()) + ". Supported are "
                    + "sslMode, trustCertificateKeyStoreUrl, trustCertificateKeyStoreType, "
                    + "trustCertificateKeyStorePassword, allowPublicKeyRetrieval, useAffectedRows, connectTimeout, "
                    + "socketTimeout, maxAllowedPacket");
        }
        return options;
    }

    private static Map<String, String> parseParameters(String query) {
        var parameters = new HashMap<String, String>();
        for (String part : query.split("&")) {
            int equals = part.indexOf('=');
            if (equals > 0) {
                parameters.put(decode(part.substring(0, equals)), decode(part.substring(equals + 1)));
            } else if (!part.isEmpty()) {
                throw invalid("parameter without a value");
            }
        }
        return parameters;
    }

    private static String decode(String text) {
        try {
            return URLDecoder.decode(text.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException _) {
            throw invalid("malformed percent encoding");
        }
    }

    private static SslMode sslMode(String text) {
        try {
            return SslMode.valueOf(text.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException _) {
            throw invalid("sslMode must be one of " + List.of(SslMode.values()));
        }
    }

    private static boolean flag(String name, String text) {
        return switch (text) {
            case "true" -> true;
            case "false" -> false;
            case null -> false;
            default -> throw invalid(name + " must be true or false");
        };
    }

    private static Duration millis(String name, String text, Duration defaultValue) {
        return text == null ? defaultValue : Duration.ofMillis(number(name, text, Integer.MAX_VALUE));
    }

    private static int number(String name, String text, int maximum) {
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

    private static IllegalArgumentException invalid(String reason) {
        return new IllegalArgumentException("Invalid MySQL URL: " + reason);
    }

    @Override
    public String toString() {
        return host + ":" + port;
    }
}
