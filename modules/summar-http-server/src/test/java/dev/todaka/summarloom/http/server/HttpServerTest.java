package dev.todaka.summarloom.http.server;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(20)
class HttpServerTest {

    private static final HttpHandler ECHO = (request, response) -> {
        byte[] body = request.getInputStream().readAllBytes();
        response.setHeader("X-Path", request.getRequestURI());
        response.getOutputStream().write(body.length == 0 ? "empty".getBytes() : body);
    };

    private HttpServer server;

    private void start(HttpHandler handler) throws IOException {
        start(HttpServer.builder(), handler);
    }

    private void start(HttpServer.Builder builder, HttpHandler handler) throws IOException {
        server = builder.port(0).address(InetAddress.getLoopbackAddress()).start(handler);
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.close();
        }
    }

    private Socket connect() throws IOException {
        var socket = new Socket(InetAddress.getLoopbackAddress(), server.getPort());
        socket.setSoTimeout(10_000);
        return socket;
    }

    /** Sends raw bytes and returns everything until the server closes the connection. */
    private String exchange(String input) throws IOException {
        try (var socket = connect()) {
            socket.getOutputStream().write(input.getBytes(StandardCharsets.ISO_8859_1));
            return readAll(socket.getInputStream());
        }
    }

    private static String readAll(InputStream in) throws IOException {
        return new String(in.readAllBytes(), StandardCharsets.ISO_8859_1).replaceAll("Date: [^\r]*\r\n", "");
    }

    private static String readUntil(InputStream in, String end) throws IOException {
        var text = new StringBuilder();
        while (text.indexOf(end) < 0) {
            int b = in.read();
            if (b < 0) {
                throw new IOException("Unexpected end after: " + text);
            }
            text.append((char) b);
        }
        return text.toString();
    }

    @Test
    void servesPipelinedRequestsInOrder() throws Exception {
        start(ECHO);
        assertEquals("""
                HTTP/1.1 200 OK\r
                Content-Length: 3\r
                X-Path: /1\r
                \r
                abcHTTP/1.1 200 OK\r
                Content-Length: 2\r
                X-Path: /2\r
                \r
                deHTTP/1.1 200 OK\r
                Connection: close\r
                Content-Length: 5\r
                X-Path: /3\r
                \r
                empty""", exchange("""
                POST /1 HTTP/1.1\r
                Host: h\r
                Content-Length: 3\r
                \r
                abcPOST /2 HTTP/1.1\r
                Host: h\r
                Transfer-Encoding: chunked\r
                \r
                2\r
                de\r
                0\r
                \r
                GET /3 HTTP/1.1\r
                Host: h\r
                Connection: close\r
                \r
                """));
    }

    @Test
    void neverParsesAnUnreadBodyAsARequest() throws Exception {
        var paths = new ArrayList<String>();
        start((request, _) -> paths.add(request.getRequestURI()));
        String smuggled = "GET /smuggled HTTP/1.1\r\nHost: h\r\n\r\n";
        String responses = exchange("POST /1 HTTP/1.1\r\nHost: h\r\nContent-Length: " + smuggled.length()
                + "\r\n\r\n" + smuggled + "GET /2 HTTP/1.1\r\nHost: h\r\nConnection: close\r\n\r\n");
        assertEquals(List.of("/1", "/2"), paths);
        assertEquals(3, responses.split("HTTP/1.1 200 OK", -1).length);
    }

    @Test
    void sendsContinueOnlyWhenTheBodyIsRead() throws Exception {
        start((request, response) -> {
            if (request.getRequestURI().equals("/read")) {
                ECHO.handle(request, response);
            }
        });
        String headers = " HTTP/1.1\r\nHost: h\r\nContent-Length: 3\r\nExpect: 100-continue\r\n\r\n";
        try (var socket = connect()) {
            socket.getOutputStream().write(("POST /read" + headers).getBytes());
            readUntil(socket.getInputStream(), "HTTP/1.1 100 Continue\r\n\r\n");
            socket.getOutputStream().write("abc".getBytes());
            assertTrue(readUntil(socket.getInputStream(), "abc").startsWith("HTTP/1.1 200 OK"));
            // Whether the client still sends the body is unknown, so the connection must be closed
            socket.getOutputStream().write(("POST /ignore" + headers).getBytes());
            socket.shutdownOutput();
            assertEquals("HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: 0\r\n\r\n",
                    readAll(socket.getInputStream()));
        }
    }

    @Test
    void streamsLargeResponsesAndHonorsDeclaredLengths() throws Exception {
        byte[] large = new byte[100_000];
        start((request, response) -> {
            if (request.getRequestURI().equals("/fixed")) {
                response.getHeaders().setContentLength(large.length);
            }
            response.getOutputStream().write(large);
        });
        try (var client = HttpClient.newHttpClient()) {
            for (String path : List.of("/fixed", "/chunked")) {
                var response = client.send(HttpRequest.newBuilder(uri(path)).build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                assertArrayEquals(large, response.body());
                assertEquals(path.equals("/fixed"), response.headers().firstValue("Content-Length").isPresent());
            }
        }
        assertTrue(exchange("GET / HTTP/1.0\r\n\r\n").endsWith("\r\n\r\n" + "\0".repeat(large.length)));
        assertFalse(exchange("HEAD / HTTP/1.1\r\nHost: h\r\nConnection: close\r\n\r\n").contains("\0"));
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + server.getPort() + path);
    }

    @Test
    void reportsErrors() throws Exception {
        start(HttpServer.builder().maxBodySize(10), (request, response) -> {
            switch (request.getRequestURI()) {
                case "/fail" -> {
                    response.setHeader("X-Partial", "yes");
                    response.getOutputStream().write(1);
                    throw new IllegalStateException("expected by the test");
                }
                case "/late" -> {
                    response.getOutputStream().write(1);
                    response.getOutputStream().flush();
                    throw new IllegalStateException("expected by the test");
                }
                default -> request.getInputStream().readAllBytes();
            }
        });
        String close = " HTTP/1.1\r\nHost: h\r\nConnection: close\r\n\r\n";
        String failure = exchange("GET /fail" + close);
        assertTrue(failure.startsWith("HTTP/1.1 500 "));
        assertFalse(failure.contains("X-Partial"));
        assertFalse(failure.contains("expected by the test"));
        // The missing last chunk tells the client that the response is incomplete
        assertTrue(exchange("GET /late" + close).endsWith("1\r\n\1\r\n"));
        assertTrue(exchange("bad\r\n\r\n").startsWith("HTTP/1.1 400 "));
        assertTrue(exchange("POST / HTTP/1.1\r\nHost: h\r\nContent-Length: 1000000\r\n\r\n" + "a".repeat(500_000))
                .startsWith("HTTP/1.1 413 "));
    }

    @Test
    void cutsOffSlowClients() throws Exception {
        start(HttpServer.builder().headerTimeout(Duration.ofMillis(300)).keepAliveTimeout(Duration.ofMillis(300))
                .readTimeout(Duration.ofMillis(300)), ECHO);
        assertEquals("", exchange(""));
        try (var socket = connect()) {
            var closed = new AtomicBoolean();
            long start = System.nanoTime();
            try {
                // Each byte arrives in time, but the head never ends
                for (int i = 0; i < 100; i++) {
                    socket.getOutputStream().write('a');
                    Thread.sleep(50);
                }
            } catch (IOException _) {
                closed.set(true);
            }
            assertTrue(closed.get());
            assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(4));
        }
        assertTrue(exchange("POST / HTTP/1.1\r\nHost: h\r\nContent-Length: 5\r\n\r\nab").startsWith("HTTP/1.1 408 "));
    }

    @Test
    void cutsOffClientsThatDoNotReadTheResponse() throws Exception {
        var ended = new CountDownLatch(1);
        start(HttpServer.builder().writeTimeout(Duration.ofMillis(300)), (_, response) -> {
            try {
                while (true) {
                    response.getOutputStream().write(new byte[8192]);
                }
            } finally {
                ended.countDown();
            }
        });
        try (var socket = connect()) {
            socket.getOutputStream().write("GET / HTTP/1.1\r\nHost: h\r\n\r\n".getBytes());
            assertTrue(ended.await(10, TimeUnit.SECONDS));
        }
    }

    @Test
    void finishesRequestsBeforeStopping() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        start((_, response) -> {
            started.countDown();
            release.await();
            response.getOutputStream().write("done".getBytes());
        });
        try (var idle = connect(); var busy = connect(); var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            busy.getOutputStream().write("GET / HTTP/1.1\r\nHost: h\r\n\r\n".getBytes());
            started.await();
            Future<Boolean> stopped = executor.submit(() -> server.stop(Duration.ofSeconds(10)));
            assertEquals("", readAll(idle.getInputStream()));
            assertFalse(stopped.isDone());
            assertThrows(IOException.class, this::connect);
            release.countDown();
            assertEquals("HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: 4\r\n\r\ndone",
                    readAll(busy.getInputStream()));
            assertTrue(stopped.get());
        }
    }

    @Test
    void interruptsHandlersThatExceedTheShutdownTimeout() throws Exception {
        var started = new CountDownLatch(1);
        var interrupted = new CountDownLatch(1);
        start((_, _) -> {
            started.countDown();
            try {
                Thread.sleep(Duration.ofMinutes(1));
            } catch (InterruptedException _) {
                interrupted.countDown();
            }
        });
        try (var socket = connect()) {
            socket.getOutputStream().write("GET / HTTP/1.1\r\nHost: h\r\n\r\n".getBytes());
            started.await();
            assertFalse(server.stop(Duration.ofMillis(100)));
            assertTrue(interrupted.await(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void doesNotReportHandlersThatReturnAfterTermination() throws Exception {
        var started = new CountDownLatch(1);
        var errors = new ConcurrentLinkedQueue<LogRecord>();
        var log = new Handler() {
            @Override
            public void publish(LogRecord entry) {
                if (entry.getLevel() == Level.SEVERE) {
                    errors.add(entry);
                }
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        var logger = Logger.getLogger(HttpServer.class.getName());
        logger.addHandler(log);
        try {
            start((_, _) -> {
                started.countDown();
                try {
                    Thread.sleep(Duration.ofMinutes(1));
                } catch (InterruptedException _) {
                    // Returns normally, as if the request had been handled
                }
            });
            try (var socket = connect()) {
                socket.getOutputStream().write("GET / HTTP/1.1\r\nHost: h\r\n\r\n".getBytes());
                started.await();
                assertFalse(server.stop(Duration.ZERO));
                // Succeeds once the thread of the connection has ended
                assertTrue(server.stop(Duration.ofSeconds(5)));
            }
            assertEquals(List.of(), errors.stream().map(LogRecord::getMessage).toList());
        } finally {
            logger.removeHandler(log);
        }
    }

    @Test
    void servesManyConcurrentConnections() throws Exception {
        start((_, response) -> {
            Thread.sleep(100);
            response.getOutputStream().write("ok".getBytes());
        });
        var results = new ArrayList<Future<String>>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 500; i++) {
                results.add(executor.submit(() ->
                        exchange("GET / HTTP/1.1\r\nHost: h\r\nConnection: close\r\n\r\n")));
            }
            for (var result : results) {
                assertTrue(result.get().endsWith("ok"));
            }
        }
    }

    @Test
    void parsesParametersAndCookies() throws Exception {
        start((request, response) -> response.getOutputStream().write(
                (request.getParameterMap() + " " + request.getCookies()).getBytes()));
        String body = "b=2&a=3";
        String response = exchange("POST /?a=1 HTTP/1.1\r\nHost: h\r\nConnection: close\r\nCookie: x=1; y=2\r\n"
                + "Content-Type: application/x-www-form-urlencoded\r\nContent-Length: " + body.length() + "\r\n\r\n" + body);
        assertTrue(response.endsWith("{a=[1, 3], b=[2]} [HttpCookie[name=x, value=1], HttpCookie[name=y, value=2]]"),
                response);
        assertTrue(exchange("GET /?a=%zz HTTP/1.1\r\nHost: h\r\nConnection: close\r\n\r\n").startsWith("HTTP/1.1 400"));
    }
}
