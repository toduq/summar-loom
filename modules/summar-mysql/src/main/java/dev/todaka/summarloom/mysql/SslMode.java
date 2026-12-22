package dev.todaka.summarloom.mysql;

/** When to use TLS, and what to check. Named as in Connector/J. */
enum SslMode {
    DISABLED,
    /** Uses TLS if the server supports it. Does not protect against active attackers. */
    PREFERRED,
    /** Requires TLS, but accepts any certificate. Does not protect against active attackers. */
    REQUIRED,
    /** Requires a certificate that a trusted authority has issued. */
    VERIFY_CA,
    /** Also requires that the certificate is valid for the name of the server. */
    VERIFY_IDENTITY
}
