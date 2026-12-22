package dev.todaka.summarloom.redis;

import static org.junit.jupiter.api.Assertions.*;

import dev.todaka.summarloom.redis.RedisProperties.Cluster;
import dev.todaka.summarloom.redis.RedisProperties.Pool;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Talks to servers that are broken or in unusual states. Needs no Redis. */
@Timeout(30)
class HostileServerTest {

    /** Answers every command with the result of a function. Null closes the connection, and "" does not answer. */
    private static final class Server implements AutoCloseable {
        final ServerSocket socket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        final List<String> commands = new CopyOnWriteArrayList<>();
        final List<Socket> connections = new CopyOnWriteArrayList<>();
        volatile Function<String, String> answers;
        /** Whether the function also answers HELLO. */
        volatile boolean refusing;

        Server(Function<String, String> answers) throws IOException {
            this.answers = answers;
            Thread.ofVirtual().start(() -> {
                try {
                    while (true) {
                        var connection = socket.accept();
                        connections.add(connection);
                        Thread.ofVirtual().start(() -> serve(connection));
                    }
                } catch (IOException _) {
                    // Closed
                }
            });
        }

        private void serve(Socket connection) {
            try (connection) {
                var in = new BufferedInputStream(connection.getInputStream());
                while (true) {
                    var words = new ArrayList<String>();
                    for (int n = number(in); n > 0; n--) {
                        int length = number(in);
                        words.add(new String(in.readNBytes(length), StandardCharsets.UTF_8));
                        in.readNBytes(2);
                    }
                    String command = String.join(" ", words);
                    commands.add(command);
                    String answer = command.startsWith("HELLO") && !refusing ? "%0\r\n" : answers.apply(command);
                    if (answer == null) {
                        return;
                    }
                    connection.getOutputStream().write(answer.getBytes(StandardCharsets.UTF_8));
                }
            } catch (IOException _) {
                // Closed by the client
            }
        }

        private static int number(InputStream in) throws IOException {
            if (in.read() < 0) {
                throw new IOException("Closed");
            }
            int number = 0;
            for (int c = in.read(); c != '\r'; c = in.read()) {
                number = number * 10 + c - '0';
            }
            in.read();
            return number;
        }

        int port() {
            return socket.getLocalPort();
        }

        long count(String prefix) {
            return commands.stream().filter(command -> command.startsWith(prefix)).count();
        }

        @Override
        public void close() throws IOException {
            socket.close();
            for (Socket connection : connections) {
                connection.close();
            }
        }
    }

    private final List<AutoCloseable> resources = new ArrayList<>();

    private Server server(Function<String, String> answers) throws IOException {
        var server = new Server(answers);
        resources.add(server);
        return server;
    }

    private StringRedisTemplate template(Server server, boolean cluster) {
        var factory = new RedisConnectionFactory(new RedisProperties(null, "127.0.0.1", server.port(), null, "secret", 0,
                "client", Duration.ofMillis(1500), Duration.ofSeconds(1), null, new Pool(2, Duration.ofSeconds(2)),
                cluster ? new Cluster(List.of("127.0.0.1:" + server.port()), 3) : null));
        resources.add(factory);
        return new StringRedisTemplate(factory);
    }

    @AfterEach
    void close() throws Exception {
        for (AutoCloseable resource : resources) {
            resource.close();
        }
    }

    /** Describes a cluster in which one node owns all slots. */
    private static String slots(String host, int port) {
        return "*1\r\n*3\r\n:0\r\n:16383\r\n*3\r\n$" + host.length() + "\r\n" + host + "\r\n:" + port + "\r\n$2\r\nid\r\n";
    }

    @Test
    void reportsErrorsWhileConnecting() throws Exception {
        var server = server(command -> "-WRONGPASS invalid username-password pair\r\n");
        server.refusing = true;
        var e = assertThrows(RedisCommandException.class, () -> template(server, false).opsForValue().get("k"));
        assertEquals("WRONGPASS", e.getCode());
        assertEquals(List.of("HELLO 3 AUTH default secret SETNAME client"), server.commands);
        server.answers = _ -> "HTTP/1.1 400 Bad Request\r\n\r\n";
        var other = assertThrows(RedisConnectionFailureException.class, () -> template(server, false).opsForValue().get("k"));
        assertFalse(other.getMessage().contains("secret"));
        server.answers = _ -> "";
        assertThrows(RedisConnectionFailureException.class, () -> template(server, false).opsForValue().get("k"));
    }

    @Test
    void neverUsesAConnectionAgainAfterAnError() throws Exception {
        for (String answer : List.of("", "?\r\n", "$5\r\nab\r\nxyz\r\n", "*2\r\n:1\r\n", ">1\r\n+x\r\n")) {
            var server = server(command -> command.equals("GET a") ? answer : "$1\r\nb\r\n");
            var template = template(server, false);
            var e = assertThrows(RedisConnectionFailureException.class, () -> template.opsForValue().get("a"));
            assertEquals(!answer.startsWith("?") && !answer.startsWith("$"), e instanceof RedisCommandTimeoutException, answer);
            assertEquals("b", template.opsForValue().get("b"));
            assertEquals(2, server.connections.size());
            assertEquals(1, server.count("GET a"), "Must not be sent again");
        }
    }

    @Test
    void ignoresMessagesBetweenReplies() throws Exception {
        var server = server(command -> ">2\r\n+invalidate\r\n*1\r\n+x\r\n$1\r\nv\r\n");
        var template = template(server, false);
        assertEquals("v", template.opsForValue().get("a"));
        assertEquals("v", template.opsForValue().get("b"));
        assertEquals(1, server.connections.size());
    }

    @Test
    void reportsUnexpectedTypes() throws Exception {
        var server = server(command -> "*1\r\n:1\r\n");
        var template = template(server, false);
        var e = assertThrows(RedisException.class, () -> template.opsForValue().get("a"));
        assertTrue(e.getMessage().contains("Unexpected type"));
        assertThrows(RedisException.class, () -> template.opsForValue().increment("a"));
    }

    @Test
    void admitsThatCommandsRanWithoutTransaction() throws Exception {
        var server = server(command -> command.equals("MULTI") ? "-NOPERM no\r\n" : command.equals("EXEC")
                ? "-ERR EXEC without MULTI\r\n" : "+OK\r\n");
        var e = assertThrows(RedisException.class, () -> template(server, false).execute(operations -> {
            operations.multi();
            operations.opsForValue().set("a", "b");
            return operations.exec();
        }));
        assertTrue(e.getMessage().contains("without a transaction"), e.getMessage());
    }

    @Test
    void doesNotFollowRedirectsForever() throws Exception {
        var holder = new Server[1];
        var server = server(command -> command.startsWith("CLUSTER") ? slots("127.0.0.1", holder[0].port())
                : "-MOVED 1 127.0.0.1:" + holder[0].port() + "\r\n");
        holder[0] = server;
        var e = assertThrows(RedisCommandException.class, () -> template(server, true).opsForValue().get("a"));
        assertEquals("MOVED", e.getCode());
        assertEquals(4, server.count("GET"));
    }

    @Test
    void retriesInAClusterOnlyIfNothingWasRun() throws Exception {
        var holder = new Server[1];
        var errors = new java.util.concurrent.ConcurrentLinkedQueue<>(List.of("-TRYAGAIN x\r\n", "-CLUSTERDOWN x\r\n",
                "-LOADING x\r\n"));
        var server = server(command -> command.startsWith("CLUSTER") ? slots("", holder[0].port())
                : command.startsWith("GET") ? errors.isEmpty() ? "$1\r\nv\r\n" : errors.poll()
                : command.startsWith("SET") ? null : "-ERR other\r\n");
        holder[0] = server;
        var template = template(server, true);
        assertEquals("v", template.opsForValue().get("a"));
        assertEquals(4, server.count("GET"));
        assertThrows(RedisConnectionFailureException.class, () -> template.opsForValue().set("a", "b"));
        assertEquals(1, server.count("SET"), "The node may have run the command");
        assertThrows(RedisCommandException.class, () -> template.opsForValue().increment("a"));
        assertEquals(1, server.count("INCRBY"));
    }

    @Test
    void announcesThatItWasSentByAnotherNode() throws Exception {
        var importing = server(command -> command.equals("ASKING") ? "+OK\r\n" : "$1\r\nv\r\n");
        var holder = new Server[1];
        var server = server(command -> command.startsWith("CLUSTER") ? slots("?", holder[0].port())
                : "-ASK 1 127.0.0.1:" + importing.port() + "\r\n");
        holder[0] = server;
        var template = template(server, true);
        assertEquals("v", template.opsForValue().get("a"));
        assertEquals("v", template.opsForValue().get("a"));
        assertEquals(2, server.count("GET"), "The owner has not changed");
        assertEquals(List.of("ASKING", "GET a", "ASKING", "GET a"), importing.commands.stream()
                .filter(command -> !command.startsWith("HELLO")).toList());
    }

    @Test
    void rejectsInvalidDescriptionsOfTheCluster() throws Exception {
        for (String answer : List.of("*0\r\n", "+OK\r\n", "*1\r\n*1\r\n:0\r\n", "_\r\n",
                "*1\r\n*3\r\n:0\r\n:99999\r\n*2\r\n$1\r\na\r\n:1\r\n", "*1\r\n*3\r\n:5\r\n:1\r\n*2\r\n$1\r\na\r\n:1\r\n",
                "*1\r\n*3\r\n:0\r\n:1\r\n*2\r\n$1\r\na\r\n:0\r\n")) {
            var server = server(command -> answer);
            assertThrows(RedisConnectionFailureException.class, () -> template(server, true).opsForValue().get("a"), answer);
        }
        var server = server(command -> "-ERR This instance has cluster support disabled\r\n");
        assertThrows(RedisCommandException.class, () -> template(server, true).opsForValue().get("a"));
    }

    @Test
    void failsAfterClosing() throws Exception {
        var server = server(command -> "$1\r\nv\r\n");
        var template = template(server, false);
        assertEquals("v", template.opsForValue().get("a"));
        ((RedisConnectionFactory) resources.getLast()).close();
        assertThrows(RedisConnectionFailureException.class, () -> template.opsForValue().get("a"));
    }
}
