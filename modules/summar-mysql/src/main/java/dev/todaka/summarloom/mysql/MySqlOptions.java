package dev.todaka.summarloom.mysql;

import dev.todaka.summarloom.core.ClientTls.Trust;
import dev.todaka.summarloom.sql.DatabaseUrl;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;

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

    private static final List<String> PREFIXES = List.of("jdbc:mysql://", "mysql://");
    private static final int DEFAULT_PORT = 3306;
    private static final int DEFAULT_MAX_PACKET = 64 * 1024 * 1024;

    static boolean acceptsUrl(String url) {
        return PREFIXES.stream().anyMatch(url::startsWith);
    }

    static MySqlOptions parse(String url, String username, String password) {
        var parsed = new DatabaseUrl("MySQL", url, PREFIXES, DEFAULT_PORT);
        String trust = parsed.take("trustCertificateKeyStoreUrl");
        String trustType = parsed.take("trustCertificateKeyStoreType");
        String trustPassword = parsed.take("trustCertificateKeyStorePassword");
        var options = new MySqlOptions(parsed.host(), parsed.port(), parsed.database(),
                parsed.takeCredential("user", username), parsed.takeCredential("password", password),
                sslMode(parsed),
                trust == null ? null : new Trust(trust, trustType == null ? "PKCS12" : trustType, trustPassword),
                parsed.takeFlag("allowPublicKeyRetrieval"), parsed.takeFlag("useAffectedRows"),
                parsed.takeDuration("connectTimeout", ChronoUnit.MILLIS, Duration.ofSeconds(10)),
                parsed.takeDuration("socketTimeout", ChronoUnit.MILLIS, Duration.ofMinutes(5)),
                parsed.takeNumber("maxAllowedPacket", 1 << 30, DEFAULT_MAX_PACKET));
        parsed.finish();
        return options;
    }

    private static SslMode sslMode(DatabaseUrl url) {
        String text = url.take("sslMode");
        try {
            return text == null ? null : SslMode.valueOf(text.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException _) {
            throw url.invalid("sslMode must be one of " + List.of(SslMode.values()));
        }
    }

    @Override
    public String toString() {
        return host + ":" + port;
    }
}
