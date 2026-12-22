package dev.todaka.summarloom.http.codec;

import dev.todaka.summarloom.http.HttpHeaders;
import dev.todaka.summarloom.http.HttpMethod;

/**
 * The request line and the headers.
 *
 * @param path the path in its encoded form, or "*" for a server-wide OPTIONS request
 * @param query the encoded query without the question mark, or null
 * @param http11 false for HTTP/1.0
 */
public record RequestHead(HttpMethod method, String path, String query, boolean http11, HttpHeaders headers) {
}
