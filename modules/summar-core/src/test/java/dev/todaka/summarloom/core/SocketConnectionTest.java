package dev.todaka.summarloom.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(20)
class SocketConnectionTest {

    /** Every operation blocks until the socket is closed, whatever the read timeout is. */
    private static final class BlockedSocket extends Socket {
        final CountDownLatch blocked = new CountDownLatch(1);
        final CountDownLatch closed = new CountDownLatch(1);

        private int block() throws IOException {
            blocked.countDown();
            try {
                closed.await();
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
            throw new SocketException("Closed");
        }

        @Override
        public void setSoTimeout(int timeout) {}

        @Override
        public InputStream getInputStream() {
            return new InputStream() {
                @Override
                public int read() throws IOException {
                    return block();
                }
            };
        }

        @Override
        public OutputStream getOutputStream() {
            return new OutputStream() {
                @Override
                public void write(int b) throws IOException {
                    block();
                }
            };
        }

        @Override
        public void close() {
            closed.countDown();
        }
    }

    private interface Operation {
        void run(SocketConnection connection) throws IOException;
    }

    private static void assertCutOff(Operation operation) throws Exception {
        var socket = new BlockedSocket();
        var connection = new SocketConnection(socket, Duration.ofMillis(50));
        connection.readTimeout(Duration.ofMillis(50));
        var failed = new CountDownLatch(1);
        Thread.ofVirtual().start(() -> {
            try {
                operation.run(connection);
            } catch (IOException _) {
                failed.countDown();
            }
        });
        socket.blocked.await();
        connection.abortIfOverdue();
        assertEquals(1, socket.closed.getCount(), "Cut off too early");
        Thread.sleep(150);
        connection.abortIfOverdue();
        assertTrue(failed.await(5, TimeUnit.SECONDS));
    }

    @Test
    void cutsOffBlockedWrites() throws Exception {
        assertCutOff(connection -> connection.output().write(1));
    }

    /** With TLS, reading can block in a write, to which the read timeout does not apply. */
    @Test
    void cutsOffReadsThatIgnoreTheirTimeout() throws Exception {
        assertCutOff(connection -> connection.reader().read());
    }
}
