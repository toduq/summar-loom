package dev.todaka.summarloom.postgres;

import dev.todaka.summarloom.core.ClientTls.Trust;
import dev.todaka.summarloom.sql.DatabaseUrl;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;

/**
 * The settings in a URL, with parameters named as in the JDBC driver of PostgreSQL.
 *
 * @param sslMode null to verify the server, except that local servers are not required to support TLS
 * @param trust the certificate of the authority, or null
 * @param channelBinding whether to prove that nobody intercepts the TLS connection
 * @param maxMessageSize the maximum size of a row
 */
record PostgresOptions(String host, int port, String database, String username, String password, SslMode sslMode,
        Trust trust, ChannelBinding channelBinding, String schema, String applicationName, Duration connectTimeout,
        Duration socketTimeout, int maxMessageSize) {

    enum ChannelBinding { DISABLE, PREFER, REQUIRE }

    private static final List<String> PREFIXES = List.of("jdbc:postgresql://", "postgresql://", "postgres://");
    private static final int DEFAULT_PORT = 5432;
    private static final int DEFAULT_MAX_MESSAGE = 64 * 1024 * 1024;

    static boolean acceptsUrl(String url) {
        return PREFIXES.stream().anyMatch(url::startsWith);
    }

    static PostgresOptions parse(String url, String username, String password) {
        var parsed = new DatabaseUrl("PostgreSQL", url, PREFIXES, DEFAULT_PORT);
        String user = parsed.takeCredential("user", username);
        if (user.isEmpty()) {
            throw parsed.invalid("the username is missing");
        }
        String rootCertificate = parsed.take("sslrootcert");
        String binding = parsed.take("channelBinding");
        String applicationName = parsed.take("ApplicationName");
        var options = new PostgresOptions(parsed.host(), parsed.port(),
                parsed.database().isEmpty() ? user : parsed.database(), user,
                parsed.takeCredential("password", password), sslMode(parsed),
                rootCertificate == null ? null : new Trust(rootCertificate, "PEM", null),
                binding == null ? ChannelBinding.PREFER
                        : constant(parsed, "channelBinding", binding, ChannelBinding.values()),
                parsed.take("currentSchema"), applicationName == null ? "Summar Loom" : applicationName,
                parsed.takeDuration("connectTimeout", ChronoUnit.SECONDS, Duration.ofSeconds(10)),
                parsed.takeDuration("socketTimeout", ChronoUnit.SECONDS, Duration.ofMinutes(5)),
                parsed.takeNumber("maxMessageSize", 1 << 30, DEFAULT_MAX_MESSAGE));
        parsed.finish();
        for (String text : new String[] {options.database, user, options.schema, options.applicationName}) {
            if (text != null && text.indexOf('\0') >= 0) {
                throw parsed.invalid("NUL characters are not allowed");
            }
        }
        return options;
    }

    private static SslMode sslMode(DatabaseUrl url) {
        String text = url.take("sslmode");
        return text == null ? null : constant(url, "sslmode", text, SslMode.values());
    }

    private static <E extends Enum<E>> E constant(DatabaseUrl url, String name, String text, E[] values) {
        for (E value : values) {
            if (value.name().equals(text.toUpperCase(Locale.ROOT).replace('-', '_'))) {
                return value;
            }
        }
        throw url.invalid(name + " must be one of " + List.of(values).toString().toLowerCase(Locale.ROOT));
    }

    @Override
    public String toString() {
        return host + ":" + port;
    }
}
