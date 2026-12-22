package dev.todaka.summarloom.http.server;

import dev.todaka.summarloom.http.HttpCookie;
import dev.todaka.summarloom.http.HttpHeaders;
import dev.todaka.summarloom.http.HttpMethod;
import dev.todaka.summarloom.http.HttpProtocolException;
import dev.todaka.summarloom.http.HttpStatus;
import dev.todaka.summarloom.http.MediaType;
import dev.todaka.summarloom.http.codec.PercentCodec;
import dev.todaka.summarloom.http.codec.RequestHead;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class ServerRequest implements HttpServerRequest {

    private static final int MAX_PARAMETERS = 1000;

    private final RequestHead head;
    private final InputStream body;
    private final InetSocketAddress remoteAddress;
    private final boolean secure;
    private final Map<String, Object> attributes = new HashMap<>();
    private Map<String, List<String>> parameters;

    ServerRequest(RequestHead head, InputStream body, InetSocketAddress remoteAddress, boolean secure) {
        this.head = head;
        this.body = body;
        this.remoteAddress = remoteAddress;
        this.secure = secure;
    }

    @Override
    public HttpMethod getMethod() {
        return head.method();
    }

    @Override
    public String getRequestURI() {
        return head.path();
    }

    @Override
    public String getQueryString() {
        return head.query();
    }

    @Override
    public HttpHeaders getHeaders() {
        return head.headers();
    }

    @Override
    public List<HttpCookie> getCookies() {
        var cookies = new ArrayList<HttpCookie>();
        for (String header : head.headers().get(HttpHeaders.COOKIE)) {
            for (String pair : header.split(";")) {
                int equals = pair.indexOf('=');
                if (equals > 0) {
                    cookies.add(new HttpCookie(pair.substring(0, equals).strip(), pair.substring(equals + 1).strip()));
                }
            }
        }
        return cookies;
    }

    @Override
    public Map<String, List<String>> getParameterMap() throws IOException {
        if (parameters == null) {
            var parsed = new LinkedHashMap<String, List<String>>();
            try {
                if (head.query() != null) {
                    PercentCodec.parseParameters(head.query(), parsed, MAX_PARAMETERS);
                }
                MediaType type = head.headers().getContentType();
                if (type != null && MediaType.APPLICATION_FORM_URLENCODED.includes(type)) {
                    String form = new String(body.readAllBytes(), StandardCharsets.UTF_8);
                    PercentCodec.parseParameters(form, parsed, MAX_PARAMETERS);
                }
            } catch (IllegalArgumentException _) {
                throw new HttpProtocolException(HttpStatus.BAD_REQUEST, "Malformed parameters");
            }
            parsed.replaceAll((_, values) -> Collections.unmodifiableList(values));
            parameters = Collections.unmodifiableMap(parsed);
        }
        return parameters;
    }

    @Override
    public InputStream getInputStream() {
        return body;
    }

    @Override
    public InetSocketAddress getRemoteAddress() {
        return remoteAddress;
    }

    @Override
    public boolean isSecure() {
        return secure;
    }

    @Override
    public Object getAttribute(String name) {
        return attributes.get(name);
    }

    @Override
    public void setAttribute(String name, Object value) {
        attributes.put(name, value);
    }
}
