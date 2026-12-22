package dev.todaka.summarloom.web;

import dev.todaka.summarloom.context.ConfigurationProperties;
import dev.todaka.summarloom.context.DataSize;
import dev.todaka.summarloom.context.DefaultValue;
import java.net.InetAddress;
import java.time.Duration;

/**
 * The settings of the web server.
 *
 * @param port the port to listen on, or 0 to select a free one
 * @param address the address to listen on; by default, all addresses of the machine
 * @param shutdown whether requests in progress may finish on shutdown
 * @param maxHttpRequestHeaderSize the limit for the request line and all headers together
 * @param maxHttpRequestBodySize the limit for request bodies
 * @param maxConnections how many connections are served at once
 * @param connectionTimeout how long to wait for a slow client while reading or writing
 * @param keepAliveTimeout how long idle connections are kept
 */
@ConfigurationProperties("server")
public record ServerProperties(
        @DefaultValue("8080") int port,
        InetAddress address,
        @DefaultValue("graceful") Shutdown shutdown,
        @DefaultValue("8KB") DataSize maxHttpRequestHeaderSize,
        @DefaultValue("2MB") DataSize maxHttpRequestBodySize,
        @DefaultValue("8192") int maxConnections,
        @DefaultValue("20s") Duration connectionTimeout,
        @DefaultValue("60s") Duration keepAliveTimeout,
        Ssl ssl,
        Error error) {

    public enum Shutdown { GRACEFUL, IMMEDIATE }

    /**
     * Enables TLS if a key store is set.
     *
     * @param keyStore the path of the key store; {@code classpath:} loads it from the application
     */
    public record Ssl(
            @DefaultValue("true") boolean enabled,
            String keyStore,
            String keyStorePassword,
            @DefaultValue("PKCS12") String keyStoreType) {

        @Override
        public String toString() {
            return "Ssl[enabled=" + enabled + ", keyStore=" + keyStore + ", keyStoreType=" + keyStoreType + "]";
        }
    }

    /** @param includeMessage whether error responses contain the message of the exception */
    public record Error(@DefaultValue("never") IncludeMessage includeMessage) {
        public enum IncludeMessage { NEVER, ALWAYS }
    }
}
