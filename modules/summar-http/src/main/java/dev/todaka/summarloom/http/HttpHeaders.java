package dev.todaka.summarloom.http;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BiConsumer;

/**
 * Header fields with case-insensitive names. Names and values are validated when they are added, so
 * that untrusted values cannot inject further headers.
 */
public final class HttpHeaders {

    public static final String ACCEPT = "Accept";
    public static final String ALLOW = "Allow";
    public static final String AUTHORIZATION = "Authorization";
    public static final String CACHE_CONTROL = "Cache-Control";
    public static final String CONNECTION = "Connection";
    public static final String CONTENT_DISPOSITION = "Content-Disposition";
    public static final String CONTENT_LENGTH = "Content-Length";
    public static final String CONTENT_TYPE = "Content-Type";
    public static final String COOKIE = "Cookie";
    public static final String DATE = "Date";
    public static final String ETAG = "ETag";
    public static final String EXPECT = "Expect";
    public static final String HOST = "Host";
    public static final String IF_NONE_MATCH = "If-None-Match";
    public static final String LOCATION = "Location";
    public static final String ORIGIN = "Origin";
    public static final String RETRY_AFTER = "Retry-After";
    public static final String SET_COOKIE = "Set-Cookie";
    public static final String TRANSFER_ENCODING = "Transfer-Encoding";
    public static final String USER_AGENT = "User-Agent";
    public static final String VARY = "Vary";
    public static final String WWW_AUTHENTICATE = "WWW-Authenticate";

    private final Map<String, List<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

    /** Returns the first value, or null if the header is absent. */
    public String getFirst(String name) {
        List<String> values = headers.get(name);
        return values == null ? null : values.getFirst();
    }

    /** Returns all values, or an empty list if the header is absent. */
    public List<String> get(String name) {
        return Collections.unmodifiableList(headers.getOrDefault(name, List.of()));
    }

    public boolean contains(String name) {
        return headers.containsKey(name);
    }

    public void add(String name, String value) {
        validate(name, value);
        headers.computeIfAbsent(name, _ -> new ArrayList<>(1)).add(value);
    }

    public void set(String name, String value) {
        validate(name, value);
        var values = new ArrayList<String>(1);
        values.add(value);
        headers.put(name, values);
    }

    public void remove(String name) {
        headers.remove(name);
    }

    public void clear() {
        headers.clear();
    }

    /** Replaces the headers whose names occur in the other headers. */
    public void putAll(HttpHeaders other) {
        other.headers.forEach((name, values) -> headers.put(name, new ArrayList<>(values)));
    }

    /** Calls the action once for every value. */
    public void forEach(BiConsumer<String, String> action) {
        headers.forEach((name, values) -> values.forEach(value -> action.accept(name, value)));
    }

    public MediaType getContentType() {
        String value = getFirst(CONTENT_TYPE);
        return value == null ? null : MediaType.parseMediaType(value);
    }

    public void setContentType(MediaType type) {
        set(CONTENT_TYPE, type.toString());
    }

    public void setContentLength(long length) {
        set(CONTENT_LENGTH, Long.toString(length));
    }

    public void setLocation(URI location) {
        set(LOCATION, location.toASCIIString());
    }

    private static void validate(String name, String value) {
        if (!isToken(name)) {
            throw new IllegalArgumentException("Invalid header name");
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < ' ' && c != '\t' || c == 0x7f || c > 0xff) {
                throw new IllegalArgumentException("Invalid character in the value of header " + name);
            }
        }
    }

    /** Tells whether the text is a token as defined by RFC 9110. */
    static boolean isToken(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean alphanumeric = c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9';
            if (!alphanumeric && "!#$%&'*+-.^_`|~".indexOf(c) < 0) {
                return false;
            }
        }
        return !text.isEmpty();
    }

    @Override
    public String toString() {
        // Values may hold credentials
        return "HttpHeaders" + headers.keySet();
    }
}
