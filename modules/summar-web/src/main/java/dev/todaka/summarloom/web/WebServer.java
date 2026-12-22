package dev.todaka.summarloom.web;

import dev.todaka.summarloom.context.Lifecycle;
import dev.todaka.summarloom.http.server.HttpHandler;
import dev.todaka.summarloom.http.server.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.time.Duration;
import java.util.function.Supplier;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/** Runs the HTTP server while the application is running. */
public final class WebServer implements Lifecycle {

    private static final System.Logger LOG = System.getLogger(WebServer.class.getName());

    private final ServerProperties properties;
    private final Duration shutdownTimeout;
    private final Supplier<HttpHandler> handler;
    private volatile HttpServer server;

    WebServer(ServerProperties properties, Duration shutdownTimeout, Supplier<HttpHandler> handler) {
        this.properties = properties;
        this.shutdownTimeout = shutdownTimeout;
        this.handler = handler;
    }

    /** Returns the port the server listens on. */
    public int getPort() {
        HttpServer running = server;
        if (running == null) {
            throw new IllegalStateException("The server is not running");
        }
        return running.getPort();
    }

    @Override
    public void start() {
        var builder = HttpServer.builder()
                .port(properties.port())
                .address(properties.address())
                .maxConnections(properties.maxConnections())
                .maxHeaderSize(Math.toIntExact(properties.maxHttpRequestHeaderSize().toBytes()))
                .maxBodySize(properties.maxHttpRequestBodySize().toBytes())
                .headerTimeout(properties.connectionTimeout())
                .readTimeout(properties.connectionTimeout())
                .writeTimeout(properties.connectionTimeout())
                .keepAliveTimeout(properties.keepAliveTimeout());
        var ssl = properties.ssl();
        boolean secure = ssl != null && ssl.enabled();
        try {
            if (secure) {
                builder.sslContext(createSslContext(ssl));
            }
            server = builder.start(handler.get());
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot start the web server: " + e.getMessage(), e);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot use the key store " + ssl.keyStore(), e);
        }
        LOG.log(System.Logger.Level.INFO, "Listening on port " + server.getPort() + (secure ? " (https)" : " (http)"));
    }

    private static SSLContext createSslContext(ServerProperties.Ssl ssl) throws IOException, GeneralSecurityException {
        if (ssl.keyStore() == null) {
            throw new IllegalStateException("server.ssl.key-store is required");
        }
        char[] password = ssl.keyStorePassword() == null ? new char[0] : ssl.keyStorePassword().toCharArray();
        var keyStore = KeyStore.getInstance(ssl.keyStoreType());
        try (InputStream in = open(ssl.keyStore())) {
            keyStore.load(in, password);
        }
        var keyManagers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keyManagers.init(keyStore, password);
        var context = SSLContext.getInstance("TLS");
        context.init(keyManagers.getKeyManagers(), null, null);
        return context;
    }

    private static InputStream open(String location) throws IOException {
        if (location.startsWith("classpath:")) {
            String resource = location.substring("classpath:".length());
            InputStream in = Thread.currentThread().getContextClassLoader()
                    .getResourceAsStream(resource.startsWith("/") ? resource.substring(1) : resource);
            if (in == null) {
                throw new IOException("Resource not found: " + location);
            }
            return in;
        }
        return Files.newInputStream(Path.of(location.startsWith("file:") ? location.substring(5) : location));
    }

    @Override
    public void stop() {
        boolean graceful = properties.shutdown() == ServerProperties.Shutdown.GRACEFUL;
        if (server.stop(graceful ? shutdownTimeout : Duration.ZERO)) {
            LOG.log(System.Logger.Level.INFO, "The web server has stopped");
        } else {
            LOG.log(System.Logger.Level.WARNING, "The web server has stopped before all requests were finished");
        }
    }

    /** Accepts requests only after all other beans have started, and stops before them. */
    @Override
    public int getPhase() {
        return Integer.MAX_VALUE;
    }
}
