package dev.todaka.summarloom.redis;

import dev.todaka.summarloom.context.ConfigurationProperties;
import dev.todaka.summarloom.context.DefaultValue;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

/**
 * The settings of Redis, named as in Spring Boot.
 *
 * @param url an address such as {@code redis://user:password@host:6379/0}, or {@code rediss://} for
 *         TLS, which replaces the host, port, username, password, and database
 * @param username the user, or null for the default user
 * @param timeout how long to wait for the reply to a command
 */
@ConfigurationProperties("summar.data.redis")
public record RedisProperties(
        String url,
        @DefaultValue("localhost") String host,
        @DefaultValue("6379") int port,
        String username,
        String password,
        @DefaultValue("0") int database,
        String clientName,
        @DefaultValue("60s") Duration timeout,
        @DefaultValue("10s") Duration connectTimeout,
        Ssl ssl,
        Pool pool,
        Cluster cluster) {

    /**
     * Whether and how to use TLS.
     *
     * @param caCertificate a PEM file with the certificates of trusted authorities, or null for those
     *         that Java trusts
     * @param verifyMode what to check
     */
    public record Ssl(@DefaultValue("false") boolean enabled, String caCertificate,
            @DefaultValue("full") VerifyMode verifyMode) {}

    public enum VerifyMode {
        /** A trusted authority must have issued the certificate for the name of the server. */
        FULL,
        /** The name is not checked, for example because the nodes of a cluster are known only by address. */
        CA,
        /** Only encrypts. Does not protect against active attackers. */
        NONE
    }

    /**
     * The pool of connections for each server.
     *
     * @param maxActive how many connections can be open to a server at once
     * @param maxWait how long to wait for a connection
     */
    public record Pool(@DefaultValue("8") int maxActive, @DefaultValue("30s") Duration maxWait) {}

    /**
     * Uses a cluster instead of a single server.
     *
     * @param nodes some of its nodes as {@code host:port}, from which the client learns the others
     * @param maxRedirects how often to try a command again while the cluster changes
     */
    public record Cluster(List<String> nodes, @DefaultValue("5") int maxRedirects) {}

    public RedisProperties {
        ssl = ssl != null ? ssl : new Ssl(false, null, VerifyMode.FULL);
        pool = pool != null ? pool : new Pool(8, Duration.ofSeconds(30));
        if (url != null) {
            URI uri = parse(url);
            ssl = new Ssl(ssl.enabled || uri.getScheme().equals("rediss"), ssl.caCertificate, ssl.verifyMode);
            host = uri.getHost();
            port = uri.getPort() < 0 ? 6379 : uri.getPort();
            String credentials = uri.getRawUserInfo();
            if (credentials != null) {
                int colon = credentials.indexOf(':');
                username = colon <= 0 ? username : decode(credentials.substring(0, colon));
                password = decode(credentials.substring(colon + 1));
            }
            String path = uri.getPath();
            if (path != null && path.length() > 1) {
                try {
                    database = Integer.parseInt(path.substring(1));
                } catch (NumberFormatException _) {
                    throw invalidUrl();
                }
            }
        }
        if (database < 0) {
            throw new IllegalArgumentException("The Redis database must not be negative");
        }
        if (cluster != null) {
            if (cluster.nodes == null || cluster.nodes.isEmpty()) {
                throw new IllegalArgumentException("The nodes of the Redis cluster are missing");
            }
            if (cluster.maxRedirects < 0) {
                throw new IllegalArgumentException("The number of redirects must not be negative");
            }
            if (database != 0) {
                throw new IllegalArgumentException("A Redis cluster has only the database 0");
            }
        }
    }

    /** Returns the settings for a single server. */
    public static RedisProperties ofUrl(String url) {
        return new RedisProperties(url, null, 0, null, null, 0, null, Duration.ofSeconds(60), Duration.ofSeconds(10),
                null, null, null);
    }

    /** Returns the settings for a cluster. */
    public static RedisProperties ofCluster(List<String> nodes, String username, String password) {
        return new RedisProperties(null, null, 0, username, password, 0, null, Duration.ofSeconds(60),
                Duration.ofSeconds(10), null, null, new Cluster(nodes, 5));
    }

    private static URI parse(String url) {
        try {
            var uri = new URI(url);
            if (("redis".equals(uri.getScheme()) || "rediss".equals(uri.getScheme())) && uri.getHost() != null
                    && uri.getQuery() == null) {
                return uri;
            }
        } catch (URISyntaxException _) {
            // Handled below. The cause contains the URL
        }
        throw invalidUrl();
    }

    /** Without the URL, which can contain a password. */
    private static IllegalArgumentException invalidUrl() {
        return new IllegalArgumentException("Invalid Redis URL. Expected redis://user:password@host:port/database");
    }

    private static String decode(String text) {
        return URLDecoder.decode(text.replace("+", "%2B"), StandardCharsets.UTF_8);
    }

    @Override
    public String toString() {
        return "RedisProperties[" + (cluster != null ? cluster.nodes : host + ":" + port) + "]";
    }
}
