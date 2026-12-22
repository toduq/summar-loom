package dev.todaka.summarloom.postgres;

import static org.junit.jupiter.api.Assertions.*;

import dev.todaka.summarloom.core.Deadline;
import dev.todaka.summarloom.sql.CannotGetConnectionException;
import dev.todaka.summarloom.sql.Connection;
import dev.todaka.summarloom.sql.DataAccessException;
import dev.todaka.summarloom.sql.DataAccessResourceFailureException;
import dev.todaka.summarloom.sql.Isolation;
import dev.todaka.summarloom.sql.QueryTimeoutException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Talks to servers that are broken or controlled by an attacker. Needs no PostgreSQL. */
@Timeout(30)
class HostileServerTest {

    /** The server side of a connection. */
    private static final class Peer {
        final Socket socket;

        Peer(Socket socket) throws IOException {
            this.socket = socket;
            socket.setTcpNoDelay(true);
        }

        private byte[] readBody() throws IOException {
            byte[] header = socket.getInputStream().readNBytes(4);
            if (header.length < 4) {
                throw new IOException("closed");
            }
            return socket.getInputStream().readNBytes(new MessageReader(header).int32() - 4);
        }

        /** Reads the messages up to the next Sync or simple query. */
        void readRequest() throws IOException {
            while (true) {
                int type = socket.getInputStream().read();
                readBody();
                if (type == 'S' || type == 'Q' || type == 'p') {
                    return;
                } else if (type < 0) {
                    throw new IOException("closed");
                }
            }
        }

        void write(MessageWriter message) throws IOException {
            socket.getOutputStream().write(message.toByteArray());
        }

        MessageWriter authentication(int method) {
            return new MessageWriter().begin('R').integer(method, 4);
        }

        void accept() throws IOException {
            readBody();
            write(authentication(0).end().begin('K').integer(1, 4).integer(2, 4).end().begin('Z').integer('I', 1).end());
        }

        /** Answers the preparation of a statement. */
        void describe(int... types) throws IOException {
            readRequest();
            var out = new MessageWriter().begin('1').end().begin('t').integer(0, 2).end().begin('T').integer(types.length, 2);
            for (int type : types) {
                out.string("c").bytes(new byte[6]).integer(type, 4).bytes(new byte[8]);
            }
            write(out.end().begin('Z').integer('I', 1).end());
        }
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
        return new PostgresDriver().configure("jdbc:postgresql://127.0.0.1:" + server.getLocalPort()
                + "/test?connectTimeout=3&" + parameters, "user", "secret").connect(Deadline.after(Duration.ofSeconds(5)));
    }

    private void assertCannotConnect(String parameters, String reason) {
        var e = assertThrows(CannotGetConnectionException.class, () -> connect(parameters));
        assertTrue(e.getMessage().contains(reason), e.getMessage());
        assertFalse(e.getMessage().contains("secret"), e.getMessage());
    }

    @Test
    void neverFallsBackToPlaintext() throws Exception {
        serve(peer -> {
            peer.readBody();
            peer.socket.getOutputStream().write('N');
        });
        assertCannotConnect("sslmode=require", "does not support TLS");
        assertEquals(0, received.get().length, "Nothing must be sent, not even the user name");
    }

    @Test
    void rejectsDataBeforeTheTlsHandshake() {
        serve(peer -> {
            peer.readBody();
            peer.socket.getOutputStream().write(new MessageWriter().integer('S', 1).begin('R').integer(0, 4).end()
                    .toByteArray());
        });
        assertCannotConnect("sslmode=require", "Unexpected data before the TLS handshake");
    }

    @Test
    void doesNotRevealThePassword() throws Exception {
        serve(peer -> {
            peer.readBody();
            peer.write(peer.authentication(3).end());
        });
        assertCannotConnect("sslmode=disable", "not sent without TLS");
        assertEquals(0, received.get().length);
    }

    @Test
    void requiresTheProofOfTheServer() {
        serve(peer -> {
            peer.readBody();
            peer.write(peer.authentication(10).string("SCRAM-SHA-256").integer(0, 1).end());
            peer.readRequest();
            peer.write(peer.authentication(0).end().begin('Z').integer('I', 1).end());
        });
        assertCannotConnect("sslmode=disable", "has not proved");
    }

    @Test
    void doesNotWeakenChannelBinding() throws Exception {
        serve(peer -> {
            peer.readBody();
            peer.write(peer.authentication(5).integer(0, 4).end());
        });
        assertCannotConnect("sslmode=disable&channelBinding=require", "does not use channel binding");
        assertEquals(0, received.get().length);
    }

    @Test
    void noticesTransactionsThatWereNotCommitted() throws Exception {
        serve(peer -> {
            peer.accept();
            peer.readRequest();
            peer.write(new MessageWriter().begin('C').string("BEGIN").end().begin('Z').integer('T', 1).end());
            peer.readRequest();
            peer.write(new MessageWriter().begin('C').string("ROLLBACK").end().begin('Z').integer('I', 1).end());
        });
        try (var connection = connect("sslmode=disable")) {
            connection.begin(Isolation.DEFAULT, false);
            assertThrows(DataAccessException.class, connection::commit);
        }
    }

    @Test
    void doesNotTrustLengths() {
        serve(peer -> {
            peer.accept();
            peer.describe(25);
            // Announces 48 MB, but sends nothing
            peer.write(new MessageWriter().begin('2').end().integer('D', 1).integer(0x3000000, 4).integer(1, 2));
        });
        try (var connection = connect("sslmode=disable");
                var result = connection.query("SELECT 1", List.of(), Duration.ofMillis(300))) {
            assertThrows(QueryTimeoutException.class, result::next);
            assertThrows(DataAccessResourceFailureException.class,
                    () -> connection.query("SELECT 1", List.of(), null));
        }
    }

    /** Random responses must cause only the documented exceptions, and never an endless loop. */
    @Test
    void survivesMalformedMessages() throws Exception {
        var random = new Random(1);
        int[] types = {16, 17, 20, 23, 25, 700, 1082, 1083, 1114, 1184, 1186, 1266, 1700, 2950, 3802, 1007, 1231, 99999};
        String messages = "D2DCEZDINST1nGA3";
        for (int i = 0; i < 1500; i++) {
            // A new server, because the client also tries to stop statements of failed connections
            stop();
            start();
            long seed = random.nextLong();
            var script = new Random(seed);
            serve(peer -> {
                peer.accept();
                int columns = script.nextInt(1, 3);
                int[] selected = script.ints(columns, 0, types.length).map(index -> types[index]).toArray();
                peer.describe(selected);
                peer.readRequest();
                var out = new MessageWriter().begin('2').end();
                for (int m = 0; m < 5; m++) {
                    char type = messages.charAt(script.nextInt(messages.length()));
                    var body = new byte[script.nextInt(16)];
                    script.nextBytes(body);
                    out.begin(type);
                    if (type == 'D' && script.nextInt(4) > 0) {
                        // A well-formed row with random values
                        out.integer(columns, 2);
                        for (int c = 0; c < columns; c++) {
                            byte[] value = new byte[script.nextInt(30)];
                            script.nextBytes(value);
                            for (int b = 0; b < value.length - 1; b++) {
                                value[b] = script.nextBoolean() ? 0 : value[b];
                            }
                            out.integer(value.length, 4).bytes(value);
                        }
                    } else {
                        out.bytes(body);
                    }
                    out.end();
                }
                peer.write(out);
                peer.socket.shutdownOutput();
            });
            try (var connection = connect("sslmode=disable")) {
                try (var result = connection.query("SELECT 1", List.of(), Duration.ofSeconds(2))) {
                    while (result.next()) {
                        for (int c = 1; c <= result.getColumnCount(); c++) {
                            try {
                                result.getObject(c);
                            } catch (DataAccessException _) {
                                // The next value may be fine
                            }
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
}
