package dev.todaka.summarloom.web;

import java.io.IOException;
import java.io.OutputStream;

/** Writes a response body of any size. Returned by controller methods. */
@FunctionalInterface
public interface StreamingResponseBody {
    void writeTo(OutputStream output) throws IOException;
}
