package dev.todaka.summarloom.http.server;

import dev.todaka.summarloom.http.HttpCookie;
import dev.todaka.summarloom.http.HttpHeaders;
import dev.todaka.summarloom.http.HttpMethod;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;

/** A request received by the server. Only valid until the handler returns. */
public interface HttpServerRequest {

    HttpMethod getMethod();

    /** Returns the path as sent by the client, still percent-encoded. */
    String getRequestURI();

    /** Returns the query as sent by the client, or null if there is none. */
    String getQueryString();

    HttpHeaders getHeaders();

    /** Returns the first value of the header, or null. */
    default String getHeader(String name) {
        return getHeaders().getFirst(name);
    }

    List<HttpCookie> getCookies();

    /**
     * Returns the decoded parameters of the query, followed by those of the body if it is an
     * URL-encoded form. Reads the body in that case.
     */
    Map<String, List<String>> getParameterMap() throws IOException;

    /** Returns the first value of the parameter, or null. */
    default String getParameter(String name) throws IOException {
        List<String> values = getParameterMap().get(name);
        return values == null ? null : values.getFirst();
    }

    /** Returns the body. It is empty if the request has none. */
    InputStream getInputStream();

    InetSocketAddress getRemoteAddress();

    /** Tells whether the request arrived over TLS. */
    boolean isSecure();

    /** Returns a value attached to the request by {@link #setAttribute}, or null. */
    Object getAttribute(String name);

    void setAttribute(String name, Object value);
}
