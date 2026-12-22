package dev.todaka.summarloom.redis;

import static org.junit.jupiter.api.Assertions.*;

import dev.todaka.summarloom.context.Binder;
import dev.todaka.summarloom.core.ByteReader;
import dev.todaka.summarloom.redis.RedisProperties.VerifyMode;
import dev.todaka.summarloom.redis.RespReader.MalformedReplyException;
import dev.todaka.summarloom.redis.RespReader.MapReply;
import dev.todaka.summarloom.redis.RespReader.Push;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class ProtocolPartsTest {

    private static Object read(String reply) throws IOException {
        return read(reply.getBytes(StandardCharsets.UTF_8));
    }

    private static Object read(byte[] reply) throws IOException {
        return new RespReader(new ByteReader(new ByteArrayInputStream(reply)::read, 1024)).read();
    }

    @Test
    void readsAllKindsOfReplies() throws Exception {
        assertEquals("OK", read("+OK\r\n"));
        assertEquals(new RedisError("ERR größer"), read("-ERR größer\r\n"));
        assertEquals("ERR", new RedisError("ERR x").code());
        assertEquals(-5L, read(":-5\r\n"));
        assertArrayEquals("a\r\nb".getBytes(StandardCharsets.UTF_8), (byte[]) read("$4\r\na\r\nb\r\n"));
        assertArrayEquals(new byte[0], (byte[]) read("$0\r\n\r\n"));
        assertNull(read("$-1\r\n"));
        assertNull(read("*-1\r\n"));
        assertNull(read("_\r\n"));
        assertEquals(List.of(1L, List.of()), read("*2\r\n:1\r\n*0\r\n"));
        assertEquals(List.of(1L), read("~1\r\n:1\r\n"));
        assertEquals(new MapReply(List.of(1L, 2L)), read("%1\r\n:1\r\n:2\r\n"));
        assertEquals(new Push(List.of("x")), read(">1\r\n+x\r\n"));
        assertEquals(true, read("#t\r\n"));
        assertEquals(false, read("#f\r\n"));
        assertEquals(1.5, read(",1.5\r\n"));
        assertEquals(Double.NEGATIVE_INFINITY, read(",-inf\r\n"));
        assertEquals(Double.NaN, read(",nan\r\n"));
        assertEquals(new BigInteger("12345678901234567890"), read("(12345678901234567890\r\n"));
        assertEquals(new RedisError("ERR long"), read("!8\r\nERR long\r\n"));
        assertArrayEquals(new byte[] {'x'}, (byte[]) read("=5\r\ntxt:x\r\n"));
        assertEquals(7L, read("|1\r\n+ttl\r\n:1\r\n:7\r\n"));
        var large = new byte[100_000];
        new Random(1).nextBytes(large);
        var out = new ByteArrayOutputStream();
        out.writeBytes("$100000\r\n".getBytes(StandardCharsets.UTF_8));
        out.writeBytes(large);
        out.writeBytes("\r\n".getBytes(StandardCharsets.UTF_8));
        assertArrayEquals(large, (byte[]) read(out.toByteArray()));
    }

    @Test
    void rejectsInvalidReplies() {
        for (String reply : List.of("?\r\n", "\r\n", "HTTP/1.1 400 Bad Request\r\n", ":x\r\n", "$-2\r\n", "$1\r\nab\r\n",
                "$99999999999\r\n", "$2147483647\r\nx", "*-5\r\n", "%2147483647\r\n", "#x\r\n", ",x\r\n", "(x\r\n",
                "=2\r\nab\r\n", "*1\r\n>1\r\n:1\r\n", "|0\r\n".repeat(1000), "*1\r\n".repeat(100_000),
                "(" + "9".repeat(5000) + "\r\n", "+" + "x".repeat(100_000) + "\r\n")) {
            assertThrows(IOException.class, () -> read(reply), reply.substring(0, Math.min(20, reply.length())));
        }
        // Must fail for lack of data, without reserving memory for what was announced
        for (String reply : List.of("$500000000\r\nabc", "*1000000000\r\n:1\r\n", "%1000000000\r\n:1\r\n", "", "+OK")) {
            var e = assertThrows(IOException.class, () -> read(reply));
            assertFalse(e instanceof MalformedReplyException, reply);
        }
    }

    @Test
    void survivesRandomReplies() {
        var random = new Random(42);
        var alphabet = "+-:$*_#,(!=~%>|0123456789tf\r\nx".toCharArray();
        for (int i = 0; i < 200_000; i++) {
            var reply = new StringBuilder();
            for (int n = random.nextInt(40); n > 0; n--) {
                reply.append(random.nextInt(4) == 0 ? "\r\n" : alphabet[random.nextInt(alphabet.length)]);
            }
            try {
                read(reply.toString());
            } catch (IOException _) {
                // The only exception that is allowed
            }
        }
    }

    @Test
    void writesCommands() {
        var out = new ByteArrayOutputStream();
        Command.of("SET").key("ä\r\n".getBytes(StandardCharsets.UTF_8)).arg(-1).arg(0.5).arg(Double.NEGATIVE_INFINITY)
                .writeTo(out);
        assertEquals("*5\r\n$3\r\nSET\r\n$4\r\nä\r\n\r\n$2\r\n-1\r\n$3\r\n0.5\r\n$4\r\n-inf\r\n",
                out.toString(StandardCharsets.UTF_8));
    }

    private static int slot(String key) {
        return Slots.of(key.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void computesSlots() {
        // The example of the cluster specification
        assertEquals(0x31c3, slot("123456789"));
        assertEquals(12182, slot("foo"));
        assertEquals(0, slot(""));
        assertEquals(slot("user1000"), slot("{user1000}.following"));
        assertEquals(slot("bar"), slot("foo{bar}{zap}"));
        assertEquals(slot("{bar"), slot("foo{{bar}}zap"));
        assertNotEquals(slot("bar"), slot("foo{}{bar}"));
        assertNotEquals(slot("foo"), slot("{foo"));
    }

    @Test
    void parsesNodes() {
        assertEquals(new RedisNode("a.example", 1), RedisNode.parse("a.example:1"));
        assertEquals(new RedisNode("::1", 1), RedisNode.parse("[::1]:1"));
        assertEquals(new RedisNode("::1", 1), new RedisError("MOVED 5 ::1:1").node(new RedisNode("x", 9)));
        assertEquals(new RedisNode("x", 1), new RedisError("MOVED 5 :1").node(new RedisNode("x", 9)));
        assertEquals(new RedisNode("x", 1), new RedisError("ASK 5 ?:1").node(new RedisNode("x", 9)));
        for (String invalid : List.of("", "a", "a:", ":1", "a:0", "a:65536", "a:-1")) {
            assertThrows(IllegalArgumentException.class, () -> RedisNode.parse(invalid), invalid);
        }
        assertThrows(RedisException.class, () -> new RedisError("MOVED").node(new RedisNode("x", 9)));
    }

    private static RedisProperties bind(Map<String, List<String>> values) {
        return Binder.ofParameters(values).bind("", RedisProperties.class);
    }

    @Test
    void bindsProperties() {
        var defaults = bind(Map.of());
        assertEquals("localhost", defaults.host());
        assertEquals(6379, defaults.port());
        assertNull(defaults.password());
        assertFalse(defaults.ssl().enabled());
        assertEquals(8, defaults.pool().maxActive());
        assertNull(defaults.cluster());

        var url = bind(Map.of("url", List.of("rediss://al%40ice:p+%2F:x@example.com/3"), "host", List.of("ignored")));
        assertEquals("example.com", url.host());
        assertEquals(6379, url.port());
        assertEquals("al@ice", url.username());
        assertEquals("p+/:x", url.password());
        assertEquals(3, url.database());
        assertTrue(url.ssl().enabled());
        assertEquals(VerifyMode.FULL, url.ssl().verifyMode());
        assertFalse(url.toString().contains("p+"));
        assertNull(RedisProperties.ofUrl("redis://:pw@h:1").username());

        var cluster = bind(Map.of("cluster.nodes", List.of("a:1", "b:2"), "timeout", List.of("5s")));
        assertEquals(List.of("a:1", "b:2"), cluster.cluster().nodes());
        assertEquals(5, cluster.cluster().maxRedirects());
        assertEquals(Duration.ofSeconds(5), cluster.timeout());

        for (var invalid : List.of(Map.of("url", List.of("http://secret@h")), Map.of("url", List.of("redis://secret@h/x")),
                Map.of("url", List.of("redis://h:secret")), Map.of("cluster.max-redirects", List.of("1")),
                Map.of("cluster.nodes", List.of("a:1", "b:1"), "database", List.of("1")))) {
            var e = assertThrows(RuntimeException.class, () -> bind(invalid));
            assertFalse(e.getMessage().contains("secret"), e.getMessage());
        }
    }

    @Test
    void convertsWithSerializers() {
        record Point(int x, int y) {}
        var json = RedisSerializer.json(Point.class);
        assertEquals("{\"x\":1,\"y\":2}", new String(json.serialize(new Point(1, 2)), StandardCharsets.UTF_8));
        assertEquals(new Point(1, 2), json.deserialize(json.serialize(new Point(1, 2))));
        assertEquals("ä", RedisSerializer.string().deserialize(RedisSerializer.string().serialize("ä")));
        assertEquals(Arrays.asList("a", null), Replies.toList(Arrays.asList(new byte[] {'a'}, null), RedisSerializer.string()));
    }
}
