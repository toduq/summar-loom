package dev.todaka.summarloom.http;

/** The supported request methods. */
public enum HttpMethod {
    GET, HEAD, POST, PUT, PATCH, DELETE, OPTIONS, TRACE;

    /** Returns the method with the given case-sensitive name, or null if it is not supported. */
    public static HttpMethod resolve(String name) {
        for (HttpMethod method : values()) {
            if (method.name().equals(name)) {
                return method;
            }
        }
        return null;
    }
}
