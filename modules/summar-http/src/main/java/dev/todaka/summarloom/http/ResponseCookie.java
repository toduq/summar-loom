package dev.todaka.summarloom.http;

import java.time.Duration;

/** A cookie for the Set-Cookie header. Create one with {@link #from}. */
public final class ResponseCookie {

    private final String header;

    private ResponseCookie(String header) {
        this.header = header;
    }

    public static Builder from(String name, String value) {
        return new Builder(name, value);
    }

    /** Returns the value of the Set-Cookie header. */
    @Override
    public String toString() {
        return header;
    }

    public static final class Builder {

        private final StringBuilder header;

        private Builder(String name, String value) {
            if (!HttpHeaders.isToken(name)) {
                throw new IllegalArgumentException("Invalid cookie name");
            }
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (c <= ' ' || c >= 0x7f || "\",;\\".indexOf(c) >= 0) {
                    throw new IllegalArgumentException("Invalid character in the value of cookie " + name);
                }
            }
            header = new StringBuilder(name).append('=').append(value);
        }

        public Builder path(String path) {
            return attribute("Path", path);
        }

        public Builder domain(String domain) {
            return attribute("Domain", domain);
        }

        /** Sets the lifetime. Zero deletes the cookie. */
        public Builder maxAge(Duration maxAge) {
            return attribute("Max-Age", Long.toString(maxAge.toSeconds()));
        }

        /** Sets SameSite to Strict, Lax, or None. */
        public Builder sameSite(String sameSite) {
            return attribute("SameSite", sameSite);
        }

        public Builder secure(boolean secure) {
            if (secure) {
                header.append("; Secure");
            }
            return this;
        }

        public Builder httpOnly(boolean httpOnly) {
            if (httpOnly) {
                header.append("; HttpOnly");
            }
            return this;
        }

        private Builder attribute(String name, String value) {
            if (value.indexOf(';') >= 0) {
                throw new IllegalArgumentException("Invalid cookie attribute " + name);
            }
            header.append("; ").append(name).append('=').append(value);
            return this;
        }

        public ResponseCookie build() {
            return new ResponseCookie(header.toString());
        }
    }
}
