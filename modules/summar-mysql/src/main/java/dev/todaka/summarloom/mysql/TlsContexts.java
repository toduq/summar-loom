package dev.todaka.summarloom.mysql;

import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;

/** Creates the settings for TLS according to the {@link SslMode}. */
final class TlsContexts {

    private TlsContexts() {}

    static SSLContext create(SslMode mode, MySqlOptions.Trust trust) throws IOException {
        try {
            var context = SSLContext.getInstance("TLS");
            if (mode == SslMode.PREFERRED || mode == SslMode.REQUIRED) {
                context.init(null, new TrustManager[] {new TrustAll()}, null);
            } else if (trust == null) {
                context.init(null, null, null);
            } else {
                var factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
                factory.init(load(trust));
                context.init(null, factory.getTrustManagers(), null);
            }
            return context;
        } catch (GeneralSecurityException e) {
            throw new IOException("Cannot set up TLS: " + e.getMessage(), e);
        }
    }

    private static KeyStore load(MySqlOptions.Trust trust) throws IOException, GeneralSecurityException {
        String location = trust.location();
        Path path = Path.of(location.startsWith("file:") ? URI.create(location).getPath() : location);
        try (InputStream in = Files.newInputStream(path)) {
            if (!trust.type().equalsIgnoreCase("PEM")) {
                var store = KeyStore.getInstance(trust.type());
                store.load(in, trust.password() == null ? null : trust.password().toCharArray());
                return store;
            }
            var store = KeyStore.getInstance(KeyStore.getDefaultType());
            store.load(null, null);
            int count = 0;
            for (var certificate : CertificateFactory.getInstance("X.509").generateCertificates(in)) {
                store.setCertificateEntry("ca" + count++, certificate);
            }
            if (count == 0) {
                throw new IOException("There is no certificate in " + path);
            }
            return store;
        }
    }

    /** For the modes that encrypt without verifying the server. */
    private static final class TrustAll extends X509ExtendedTrustManager {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String type, Socket socket) {}

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String type, Socket socket) {}

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String type, SSLEngine engine) {}

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String type, SSLEngine engine) {}

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String type) {}

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String type) {}

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }
}
