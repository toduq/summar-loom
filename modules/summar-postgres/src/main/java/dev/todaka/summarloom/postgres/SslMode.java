package dev.todaka.summarloom.postgres;

import java.util.Locale;

/** When to use TLS, and what to check. Named as in libpq, with underscores for hyphens. */
enum SslMode {
    DISABLE,
    /** Uses TLS if the server supports it. Does not protect against active attackers. */
    PREFER,
    /** Requires TLS, but accepts any certificate. Does not protect against active attackers. */
    REQUIRE,
    /** Requires a certificate that a trusted authority has issued. */
    VERIFY_CA,
    /** Also requires that the certificate is valid for the name of the server. */
    VERIFY_FULL;

    @Override
    public String toString() {
        return name().toLowerCase(Locale.ROOT).replace('_', '-');
    }
}
