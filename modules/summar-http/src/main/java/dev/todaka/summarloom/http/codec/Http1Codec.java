package dev.todaka.summarloom.http.codec;

import dev.todaka.summarloom.core.ByteReader;
import dev.todaka.summarloom.http.HttpHeaders;
import dev.todaka.summarloom.http.HttpMethod;
import dev.todaka.summarloom.http.HttpProtocolException;
import dev.todaka.summarloom.http.HttpStatus;
import dev.todaka.summarloom.http.HttpStatusCode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * The HTTP/1.1 message format (RFC 9112).
 *
 * <p>Messages that different implementations could interpret differently are rejected instead of
 * repaired, because such differences allow request smuggling.
 */
public final class Http1Codec {

    private static final int MAX_HEADER_COUNT = 100;

    private Http1Codec() {}

    /**
     * Reads the head of a request.
     *
     * @param maxBytes the limit for the request line and all headers together
     */
    public static RequestHead readRequestHead(ByteReader reader, int maxBytes) throws IOException {
        try {
            return readHead(reader, maxBytes);
        } catch (ByteReader.LimitExceededException _) {
            throw new HttpProtocolException(HttpStatus.REQUEST_HEADER_FIELDS_TOO_LARGE, "Request head is too large");
        } catch (ByteReader.MalformedLineException e) {
            throw badRequest(e.getMessage());
        } catch (IllegalArgumentException _) {
            throw badRequest("Malformed header");
        }
    }

    private static RequestHead readHead(ByteReader reader, int maxBytes) throws IOException {
        String requestLine = reader.readLine(maxBytes);
        if (requestLine != null && requestLine.isEmpty()) {
            // RFC 9112 2.2: tolerate one empty line before the request
            requestLine = reader.readLine(maxBytes);
        }
        if (requestLine == null) {
            throw new java.io.EOFException("Connection closed before a request");
        }
        String[] parts = requestLine.split(" ", -1);
        if (parts.length != 3) {
            throw badRequest("Malformed request line");
        }
        boolean http11 = parts[2].equals("HTTP/1.1");
        if (!http11 && !parts[2].equals("HTTP/1.0")) {
            throw parts[2].matches("HTTP/\\d\\.\\d")
                    ? new HttpProtocolException(HttpStatus.HTTP_VERSION_NOT_SUPPORTED, "Unsupported HTTP version")
                    : badRequest("Malformed request line");
        }
        HttpMethod method = HttpMethod.resolve(parts[0]);
        if (method == null) {
            throw new HttpProtocolException(HttpStatus.NOT_IMPLEMENTED, "Unsupported method");
        }
        HttpHeaders headers = readHeaders(reader, maxBytes - requestLine.length() - 2);
        if (headers.get(HttpHeaders.HOST).size() > 1 || http11 && !headers.contains(HttpHeaders.HOST)) {
            throw badRequest("Exactly one Host header is required");
        }
        return target(method, parts[1], http11, headers);
    }

    private static RequestHead target(HttpMethod method, String target, boolean http11, HttpHeaders headers)
            throws HttpProtocolException {
        for (int i = 0; i < target.length(); i++) {
            char c = target.charAt(i);
            if (c <= ' ' || c >= 0x7f || "\"#<>\\^`{|}".indexOf(c) >= 0) {
                throw badRequest("Invalid character in the request target");
            }
        }
        if (target.regionMatches(true, 0, "http://", 0, 7) || target.regionMatches(true, 0, "https://", 0, 8)) {
            // Absolute form: its authority takes precedence over the Host header
            int start = target.indexOf("//") + 2;
            int end = start;
            while (end < target.length() && target.charAt(end) != '/' && target.charAt(end) != '?') {
                end++;
            }
            if (start == end) {
                throw badRequest("Malformed request target");
            }
            headers.set(HttpHeaders.HOST, target.substring(start, end));
            target = target.substring(end);
            if (!target.startsWith("/")) {
                target = "/" + target;
            }
        }
        if (!target.startsWith("/") && !(target.equals("*") && method == HttpMethod.OPTIONS)) {
            throw badRequest("Malformed request target");
        }
        int question = target.indexOf('?');
        return question < 0
                ? new RequestHead(method, target, null, http11, headers)
                : new RequestHead(method, target.substring(0, question), target.substring(question + 1),
                        http11, headers);
    }

    private static HttpHeaders readHeaders(ByteReader reader, int maxBytes) throws IOException {
        var headers = new HttpHeaders();
        int remaining = maxBytes;
        for (int count = 0; ; count++) {
            String line = reader.readLine(remaining);
            if (line == null) {
                throw new java.io.EOFException("Connection closed in the middle of the headers");
            }
            if (line.isEmpty()) {
                return headers;
            }
            remaining -= line.length() + 2;
            if (count == MAX_HEADER_COUNT) {
                throw new HttpProtocolException(HttpStatus.REQUEST_HEADER_FIELDS_TOO_LARGE, "Too many headers");
            }
            int colon = line.indexOf(':');
            // Also rejects folded lines and whitespace before the colon: neither is a valid name
            if (colon <= 0) {
                throw badRequest("Malformed header");
            }
            headers.add(line.substring(0, colon), trim(line.substring(colon + 1)));
        }
    }

    private static String trim(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && (value.charAt(start) == ' ' || value.charAt(start) == '\t')) {
            start++;
        }
        while (start < end && (value.charAt(end - 1) == ' ' || value.charAt(end - 1) == '\t')) {
            end--;
        }
        return value.substring(start, end);
    }

    /** Opens the body of a request, or returns null if it has none. */
    public static InputStream openRequestBody(RequestHead head, ByteReader reader, long maxBytes)
            throws HttpProtocolException {
        HttpHeaders headers = head.headers();
        List<String> encodings = headers.get(HttpHeaders.TRANSFER_ENCODING);
        List<String> lengths = headers.get(HttpHeaders.CONTENT_LENGTH);
        if (!encodings.isEmpty()) {
            if (!lengths.isEmpty() || !head.http11()) {
                throw badRequest("Ambiguous message length");
            }
            if (encodings.size() != 1 || !encodings.getFirst().equalsIgnoreCase("chunked")) {
                throw new HttpProtocolException(HttpStatus.NOT_IMPLEMENTED, "Unsupported transfer encoding");
            }
            return new ChunkedInput(reader, maxBytes);
        }
        if (lengths.isEmpty()) {
            return null;
        }
        String length = lengths.getFirst();
        if (lengths.size() != 1 || !length.matches("[0-9]{1,18}")) {
            throw badRequest("Invalid Content-Length");
        }
        long value = Long.parseLong(length);
        return value == 0 ? null : new FixedLengthInput(reader, value, maxBytes);
    }

    /** Tells whether the client allows the connection to be used for another request. */
    public static boolean isPersistent(RequestHead head) {
        return head.http11() && !hasOption(head.headers(), HttpHeaders.CONNECTION, "close");
    }

    /** Tells whether a header with a comma-separated list contains the option. */
    public static boolean hasOption(HttpHeaders headers, String name, String option) {
        for (String value : headers.get(name)) {
            for (String part : value.toLowerCase(Locale.ROOT).split(",")) {
                if (part.strip().equals(option)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Encodes the status line and the headers, including the empty line that ends them. */
    public static byte[] encodeResponseHead(HttpStatusCode status, HttpHeaders headers) {
        var head = new StringBuilder(256).append("HTTP/1.1 ").append(status.value()).append(' ');
        if (status instanceof HttpStatus known) {
            head.append(known.getReasonPhrase());
        }
        head.append("\r\n");
        headers.forEach((name, value) -> head.append(name).append(": ").append(value).append("\r\n"));
        return head.append("\r\n").toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    static HttpProtocolException badRequest(String message) {
        return new HttpProtocolException(HttpStatus.BAD_REQUEST, message);
    }

    static HttpProtocolException tooLarge(long maxBytes) {
        return new HttpProtocolException(HttpStatus.CONTENT_TOO_LARGE, "Body exceeds " + maxBytes + " bytes");
    }
}
