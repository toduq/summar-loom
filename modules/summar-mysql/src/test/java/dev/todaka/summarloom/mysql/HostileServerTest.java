package dev.todaka.summarloom.mysql;

import static org.junit.jupiter.api.Assertions.*;

import dev.todaka.summarloom.core.Deadline;
import dev.todaka.summarloom.sql.CannotGetConnectionException;
import dev.todaka.summarloom.sql.Connection;
import dev.todaka.summarloom.sql.DataAccessException;
import dev.todaka.summarloom.sql.DataAccessResourceFailureException;
import dev.todaka.summarloom.sql.QueryTimeoutException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Talks to servers that are broken or controlled by an attacker. Needs no MySQL. */
@Timeout(30)
class HostileServerTest {

    private static final int ALL_WITHOUT_TLS = ~(1 << 11);

    /** The server side of a connection. */
    private static final class Peer {
        final Socket socket;
        int sequence;

        Peer(Socket socket) throws IOException {
            this.socket = socket;
            socket.setTcpNoDelay(true);
        }

        byte[] read() throws IOException {
            byte[] header = socket.getInputStream().readNBytes(4);
            if (header.length < 4) {
                throw new IOException("closed");
            }
            sequence = header[3] + 1;
            return socket.getInputStream().readNBytes(
                    header[0] & 0xff | (header[1] & 0xff) << 8 | (header[2] & 0xff) << 16);
        }

        void write(byte[] payload) throws IOException {
            write(payload, new byte[0]);
        }

        private void write(byte[] payload, byte[] following) throws IOException {
            socket.getOutputStream().write(new PacketWriter().integer(payload.length, 3).integer(sequence++, 1)
                    .bytes(payload).bytes(following).toByteArray());
        }

        void greet(int capabilities) throws IOException {
            greet(capabilities, new byte[0]);
        }

        void greet(int capabilities, byte[] following) throws IOException {
            write(new PacketWriter().integer(10, 1).nullTerminated("9.9").integer(7, 4).bytes(new byte[8]).integer(0, 1)
                    .integer(capabilities, 2).integer(255, 1).integer(2, 2).integer(capabilities >>> 16, 2)
                    .integer(21, 1).bytes(new byte[10]).bytes(new byte[13])
                    .nullTerminated("caching_sha2_password").toByteArray(), following);
        }

        /** Lets the client in and answers its first commands. */
        void accept() throws IOException {
            greet(ALL_WITHOUT_TLS);
            read();
            write(OK);
            read();
            write(OK);
            read();
            write(new byte[] {3});
            for (int i = 0; i < 3; i++) {
                write(column(Column.VAR_STRING));
            }
            write(new PacketWriter().prefixed("id".getBytes()).prefixed("1000".getBytes()).prefixed("0".getBytes())
                    .toByteArray());
            write(END);
        }
    }

    private static final byte[] OK = {0, 0, 0, 2, 0, 0, 0};
    private static final byte[] END = {(byte) 0xfe, 0, 0, 2, 0, 0, 0};

    private static byte[] column(int type) {
        var out = new PacketWriter();
        for (int i = 0; i < 6; i++) {
            out.prefixed("c".getBytes());
        }
        return out.integer(12, 1).integer(255, 2).integer(100, 4).integer(type, 1).integer(0, 2).integer(0, 3).toByteArray();
    }

    @FunctionalInterface
    private interface Script {
        void run(Peer peer) throws IOException;
    }

    private ServerSocket server;
    private final CompletableFuture<byte[]> received = new CompletableFuture<>();

    @BeforeEach
    void start() throws IOException {
        server = new ServerSocket(0, 10, InetAddress.getLoopbackAddress());
    }

    @AfterEach
    void stop() throws IOException {
        server.close();
    }

    private void serve(Script script) {
        Thread.ofVirtual().start(() -> {
            try (var socket = server.accept()) {
                script.run(new Peer(socket));
                // Everything the client sends afterwards
                received.complete(socket.getInputStream().readAllBytes());
            } catch (IOException e) {
                received.completeExceptionally(e);
            }
        });
    }

    private Connection connect(String parameters) {
        return new MySqlDriver().configure("jdbc:mysql://127.0.0.1:" + server.getLocalPort() + "/test?connectTimeout=3000"
                + parameters, "user", "secret").connect(Deadline.after(Duration.ofSeconds(5)));
    }

    private void assertCannotConnect(String parameters, String reason) {
        var e = assertThrows(CannotGetConnectionException.class, () -> connect(parameters));
        assertTrue(e.getMessage().contains(reason), e.getMessage());
        assertFalse(e.getMessage().contains("secret"), e.getMessage());
    }

    @Test
    void neverFallsBackToPlaintext() throws Exception {
        serve(peer -> peer.greet(ALL_WITHOUT_TLS));
        assertCannotConnect("&sslMode=REQUIRED", "does not support TLS");
        assertEquals(0, received.get().length, "Nothing must be sent, not even the user name");
    }

    @Test
    void rejectsDataBeforeTheTlsHandshake() {
        serve(peer -> {
            // Sent together with the greeting by an attacker, to be taken for data received through TLS
            var injected = new PacketWriter().integer(OK.length, 3).integer(1, 1).bytes(OK).toByteArray();
            peer.greet(~0, injected);
        });
        assertCannotConnect("&sslMode=REQUIRED", "Unexpected data before the TLS handshake");
    }

    @Test
    void doesNotRevealThePassword() throws Exception {
        serve(peer -> {
            peer.greet(ALL_WITHOUT_TLS);
            peer.read();
            peer.write(new byte[] {1, 4});
        });
        assertCannotConnect("&sslMode=DISABLED", "allowPublicKeyRetrieval");
        assertEquals(0, received.get().length);
    }

    @Test
    void refusesInsecureAuthentication() throws Exception {
        serve(peer -> {
            peer.greet(ALL_WITHOUT_TLS);
            peer.read();
            peer.write(new PacketWriter().integer(0xfe, 1).nullTerminated("mysql_clear_password")
                    .bytes(new byte[21]).toByteArray());
        });
        assertCannotConnect("&sslMode=DISABLED", "mysql_clear_password");
        assertEquals(0, received.get().length);
    }

    @Test
    void refusesToSendLocalFiles() throws Exception {
        serve(peer -> {
            peer.accept();
            peer.read();
            peer.write(new PacketWriter().integer(0xfb, 1).bytes("/etc/passwd".getBytes()).toByteArray());
        });
        try (var connection = connect("")) {
            var e = assertThrows(DataAccessResourceFailureException.class,
                    () -> connection.query("SELECT 1", List.of(), null));
            assertTrue(e.getMessage().contains("refused"), e.getMessage());
            assertFalse(connection.isReusable());
        }
        assertEquals(0, received.get().length);
    }

    @Test
    void doesNotTrustLengths() {
        serve(peer -> {
            peer.accept();
            peer.read();
            // Announces 16 MB, but sends nothing
            peer.socket.getOutputStream().write(new byte[] {(byte) 0xfe, (byte) 0xff, (byte) 0xff, 1, 1});
        });
        try (var connection = connect("")) {
            assertThrows(QueryTimeoutException.class,
                    () -> connection.query("SELECT 1", List.of(), Duration.ofMillis(200)));
            assertThrows(DataAccessResourceFailureException.class,
                    () -> connection.query("SELECT 1", List.of(), null));
        }
    }

    @Test
    void reportsRefusedConnections() {
        serve(peer -> peer.write(new PacketWriter().integer(0xff, 1).integer(1040, 2)
                .bytes("Too many connections".getBytes()).toByteArray()));
        var e = assertThrows(DataAccessResourceFailureException.class, () -> connect(""));
        assertEquals(1040, e.getErrorCode());
    }

    /** Random responses must cause only the documented exceptions, and never an endless loop. */
    @Test
    void survivesMalformedPackets() throws Exception {
        var random = new Random(1);
        int[] types = {Column.TINY, Column.LONGLONG, Column.DATETIME, Column.TIME, Column.NEWDECIMAL, Column.BIT,
            Column.VAR_STRING, Column.DOUBLE, Column.NULL, 200};
        for (int i = 0; i < 1500; i++) {
            // A new server, because the client also tries to stop statements of failed connections
            stop();
            start();
            long seed = random.nextLong();
            var script = new Random(seed);
            serve(peer -> {
                peer.accept();
                peer.read();
                if (script.nextBoolean()) {
                    int columns = script.nextInt(1, 4);
                    peer.write(new byte[] {(byte) columns});
                    for (int c = 0; c < columns; c++) {
                        peer.write(column(types[script.nextInt(types.length)]));
                    }
                }
                for (int p = 0; p < 4; p++) {
                    var packet = new byte[script.nextInt(12)];
                    script.nextBytes(packet);
                    peer.write(packet);
                }
                peer.socket.shutdownOutput();
            });
            try (var connection = connect("&sslMode=DISABLED")) {
                try (var result = connection.query("SELECT 1", List.of(), Duration.ofSeconds(2))) {
                    while (result.next()) {
                        for (int c = 1; c <= result.getColumnCount(); c++) {
                            result.getObject(c);
                        }
                    }
                }
            } catch (DataAccessException _) {
                // As expected
            } catch (Throwable e) {
                throw new AssertionError("Seed " + seed, e);
            }
        }
    }

    @Test
    void decodesPacketsLargerThanOnePart() throws Exception {
        var text = "x".repeat(PacketChannel.MAX_PART + 10);
        serve(peer -> {
            peer.accept();
            peer.read();
            peer.write(new byte[] {1});
            peer.write(column(Column.VAR_STRING));
            byte[] row = new PacketWriter().prefixed(text.getBytes(StandardCharsets.US_ASCII)).toByteArray();
            peer.write(java.util.Arrays.copyOf(row, PacketChannel.MAX_PART));
            peer.write(java.util.Arrays.copyOfRange(row, PacketChannel.MAX_PART, row.length));
            peer.write(END);
        });
        try (var connection = connect(""); var result = connection.query("SELECT 1", List.of(), null)) {
            assertTrue(result.next());
            assertEquals(text, result.getString(1));
            assertFalse(result.next());
        }
    }
}
