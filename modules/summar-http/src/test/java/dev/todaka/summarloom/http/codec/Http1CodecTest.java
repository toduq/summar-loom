package dev.todaka.summarloom.http.codec;

import static org.junit.jupiter.api.Assertions.*;

import dev.todaka.summarloom.core.ByteReader;
import dev.todaka.summarloom.http.HttpMethod;
import dev.todaka.summarloom.http.HttpProtocolException;
import dev.todaka.summarloom.http.HttpStatus;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class Http1CodecTest {

    private static ByteReader reader(String input) {
        return new ByteReader(new ByteArrayInputStream(input.getBytes(StandardCharsets.ISO_8859_1))::read, 16);
    }

    private static RequestHead head(String input) throws IOException {
        return Http1Codec.readRequestHead(reader(input), 1000);
    }

    /** Reads a request like the server does, and returns its body. */
    private static String body(String input, long max) throws IOException {
        var reader = reader(input);
        var body = Http1Codec.openRequestBody(Http1Codec.readRequestHead(reader, 1000), reader, max);
        return body == null ? null : new String(body.readAllBytes(), StandardCharsets.ISO_8859_1);
    }

    private static void assertRejected(HttpStatus status, String input) {
        var e = assertThrows(HttpProtocolException.class, () -> body(input, 100));
        assertEquals(status, e.getStatus());
    }

    @Test
    void parsesARequest() throws Exception {
        var head = head("\r\nGET /a%20b?x=1&y HTTP/1.1\r\nHost: h\r\nX-A:  1 \t\r\nx-a:2\r\n\r\n");
        assertEquals(HttpMethod.GET, head.method());
        assertEquals("/a%20b", head.path());
        assertEquals("x=1&y", head.query());
        assertEquals(List.of("1", "2"), head.headers().get("X-a"));
        assertTrue(Http1Codec.isPersistent(head));
        assertFalse(Http1Codec.isPersistent(head("GET / HTTP/1.1\r\nHost: h\r\nConnection: x, Close\r\n\r\n")));
        assertFalse(Http1Codec.isPersistent(head("GET / HTTP/1.0\r\n\r\n")));
    }

    @Test
    void parsesAbsoluteTargets() throws Exception {
        var head = head("GET http://real?q HTTP/1.1\r\nHost: other\r\n\r\n");
        assertEquals("/", head.path());
        assertEquals("q", head.query());
        assertEquals("real", head.headers().getFirst("Host"));
        assertEquals("*", head("OPTIONS * HTTP/1.1\r\nHost: h\r\n\r\n").path());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "GET /\r\n\r\n",
        "GET  / HTTP/1.1\r\nHost: h\r\n\r\n",
        "GET / HTTP/1.1 \r\nHost: h\r\n\r\n",
        "GET / HTTP/1.1\nHost: h\n\n",
        "GET / HTTP/1.1\r\n\r\n",
        "GET / HTTP/1.1\r\nHost: a\r\nHost: b\r\n\r\n",
        "GET / HTTP/1.1\r\nHost : h\r\n\r\n",
        "GET / HTTP/1.1\r\nHost: h\r\n folded\r\n\r\n",
        "GET / HTTP/1.1\r\nHost: h\r\nX: a\0b\r\n\r\n",
        "GET / HTTP/1.1\r\nHost: h\r\n: x\r\n\r\n",
        "GET a HTTP/1.1\r\nHost: h\r\n\r\n",
        "GET * HTTP/1.1\r\nHost: h\r\n\r\n",
        "GET /{a} HTTP/1.1\r\nHost: h\r\n\r\n",
        "GET /\u00e9 HTTP/1.1\r\nHost: h\r\n\r\n",
    })
    void rejectsMalformedHeads(String input) {
        assertRejected(HttpStatus.BAD_REQUEST, input);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "Content-Length: 3\r\nTransfer-Encoding: chunked",
        "Content-Length: 3\r\nContent-Length: 3",
        "Content-Length: 3, 3",
        "Content-Length: +3",
        "Content-Length: -1",
        "Content-Length: 0x3",
        "Content-Length: 99999999999999999999",
        "Content-Length:",
    })
    void rejectsAmbiguousLengths(String headers) {
        assertRejected(HttpStatus.BAD_REQUEST, "POST / HTTP/1.1\r\nHost: h\r\n" + headers + "\r\n\r\nabc");
    }

    @Test
    void rejectsUnsupportedFeatures() {
        assertRejected(HttpStatus.NOT_IMPLEMENTED, "BREW / HTTP/1.1\r\nHost: h\r\n\r\n");
        assertRejected(HttpStatus.HTTP_VERSION_NOT_SUPPORTED, "GET / HTTP/2.0\r\nHost: h\r\n\r\n");
        assertRejected(HttpStatus.NOT_IMPLEMENTED,
                "POST / HTTP/1.1\r\nHost: h\r\nTransfer-Encoding: gzip, chunked\r\n\r\n0\r\n\r\n");
        assertRejected(HttpStatus.BAD_REQUEST,
                "POST / HTTP/1.0\r\nHost: h\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n");
    }

    @Test
    void limitsTheHead() {
        assertRejected(HttpStatus.REQUEST_HEADER_FIELDS_TOO_LARGE, "GET /" + "a".repeat(2000));
        assertRejected(HttpStatus.REQUEST_HEADER_FIELDS_TOO_LARGE,
                "GET / HTTP/1.1\r\n" + "a: b\r\n".repeat(101) + "\r\n");
        assertRejected(HttpStatus.REQUEST_HEADER_FIELDS_TOO_LARGE,
                "GET / HTTP/1.1\r\n" + ("a: " + "b".repeat(100) + "\r\n").repeat(11) + "\r\n");
    }

    @Test
    void readsBodies() throws Exception {
        String post = "POST / HTTP/1.1\r\nHost: h\r\n";
        assertNull(body(post + "\r\n", 100));
        assertEquals("abc", body(post + "Content-Length: 3\r\n\r\nabcdef", 3));
        assertEquals("abcdefghij", body(post
                + "Transfer-Encoding: chunked\r\n\r\n3;x=y\r\nabc\r\n7\r\ndefghij\r\n0\r\nT: x\r\n\r\nnext", 10));
        assertRejected(HttpStatus.CONTENT_TOO_LARGE, post + "Content-Length: 101\r\n\r\n");
        assertRejected(HttpStatus.CONTENT_TOO_LARGE, post + "Transfer-Encoding: chunked\r\n\r\nffff\r\n");
        assertRejected(HttpStatus.BAD_REQUEST, post + "Content-Length: 5\r\n\r\nabc");
    }

    @ParameterizedTest
    @ValueSource(strings = {"3\r\nabcd\r\n0\r\n\r\n", "3\nabc\r\n0\r\n\r\n", "+3\r\nabc\r\n0\r\n\r\n", "\r\n", "3 \r\nabc\r\n0\r\n\r\n",
            "3\r\nabc\r\n", "3\r\nabc\r\n0\r\n", "ffffffffffffffff\r\n"})
    void rejectsMalformedChunks(String body) {
        assertRejected(HttpStatus.BAD_REQUEST, "POST / HTTP/1.1\r\nHost: h\r\nTransfer-Encoding: chunked\r\n\r\n" + body);
    }

    @Test
    void survivesRandomMutations() {
        var random = new Random(42);
        String seed = "POST /a?b=c HTTP/1.1\r\nHost: h\r\nTransfer-Encoding: chunked\r\nX: y\r\n\r\n3\r\nabc\r\n0\r\n\r\n";
        for (int i = 0; i < 50_000; i++) {
            var mutated = new StringBuilder(seed);
            for (int j = random.nextInt(4); j >= 0; j--) {
                mutated.setCharAt(random.nextInt(seed.length()), "\r\n :;/?0fA\0\u00ff,%".charAt(random.nextInt(14)));
            }
            try {
                body(mutated.toString(), 100);
            } catch (IOException _) {
                // Never a RuntimeException
            }
        }
    }

    @Test
    void decodesParameters() {
        assertEquals(Map.of("a", List.of("1 2", "+"), "b", List.of(""), "日", List.of("=")),
                PercentCodec.parseParameters("a=1+2&&a=%2B&b&%E6%97%A5==", 10));
        for (String bad : List.of("%", "%4", "%zz", "%ff", "%c0%80")) {
            assertThrows(IllegalArgumentException.class, () -> PercentCodec.decode(bad, false), bad);
        }
        assertThrows(IllegalArgumentException.class, () -> PercentCodec.parseParameters("a&b&c", 2));
    }
}
