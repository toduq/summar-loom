package dev.todaka.summarloom.web;

import static org.junit.jupiter.api.Assertions.*;

import dev.todaka.summarloom.context.ApplicationContext;
import dev.todaka.summarloom.context.SummarApplication;
import dev.todaka.summarloom.json.JsonMapper;
import dev.todaka.summarloom.web.sample.WebApplication;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@Timeout(30)
class WebApplicationTest {

    private static ApplicationContext context;
    private static HttpClient client;

    @BeforeAll
    static void start() {
        context = SummarApplication.run(WebApplication.class, "--server.port=0");
        client = HttpClient.newHttpClient();
    }

    @AfterAll
    static void stop() {
        client.close();
        context.close();
    }

    private static HttpResponse<String> send(String method, String path, String body, String... headers)
            throws Exception {
        var request = HttpRequest.newBuilder(
                URI.create("http://localhost:" + context.getBean(WebServer.class).getPort() + path));
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body));
        if (headers.length > 0) {
            request.headers(headers);
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> get(String path, String... headers) throws Exception {
        return send("GET", path, null, headers);
    }

    private static HttpResponse<String> post(String path, String type, String body) throws Exception {
        return send("POST", path, body, "Content-Type", type);
    }

    private static String header(HttpResponse<?> response, String name) {
        return response.headers().firstValue(name).orElse(null);
    }

    @Test
    void returnsJson() throws Exception {
        var response = get("/users/5");
        assertEquals(200, response.statusCode());
        assertEquals("application/json", header(response, "Content-Type"));
        assertEquals("{\"id\":5,\"name\":\"user\"}", response.body());
        assertEquals("get", header(response, "X-Handler"));
        assertEquals("[{\"id\":1,\"name\":\"none\"}]", get("/users").body());
        assertEquals("[{\"id\":2,\"name\":\"a b\"}]", get("/users?page=2&q=a+b").body());
    }

    @Test
    void prefersSpecificPathsAndReadsHeadersAndCookies() throws Exception {
        var response = get("/users/me", "X-Name", "n", "Cookie", "a=b; session=s");
        assertEquals("{\"id\":0,\"name\":\"n/s\"}", response.body());
        assertNull(header(response, "X-Handler"));
        assertEquals("{\"id\":0,\"name\":\"n/null\"}", get("/users/me", "X-Name", "n").body());
        assertEquals(400, get("/users/me").statusCode());
    }

    @Test
    void readsAndValidatesJson() throws Exception {
        var created = post("/users", "application/json; charset=utf-8", "{\"id\":7,\"name\":\"日本\"}");
        assertEquals(201, created.statusCode());
        assertEquals("/users/7", header(created, "Location"));
        assertEquals("{\"id\":7,\"name\":\"日本\"}", created.body());
        var invalid = post("/users", "application/json", "{\"id\":7,\"name\":\" \"}");
        assertEquals(400, invalid.statusCode());
        assertEquals("[{\"field\":\"name\",\"message\":\"must not be blank\"}]", invalid.body());
        assertEquals(400, post("/users", "application/json", "{").statusCode());
        assertEquals(400, post("/users", "application/json", "").statusCode());
        assertEquals(415, post("/users", "text/plain", "{}").statusCode());
        assertEquals(415, send("POST", "/users", "{}").statusCode());
        assertEquals(413, post("/users", "application/json", " ".repeat(3_000_000)).statusCode());
    }

    @Test
    void writesOtherTypes() throws Exception {
        var text = get("/text", "Accept", "text/html,*/*");
        assertEquals("text/plain;charset=UTF-8", header(text, "Content-Type"));
        assertEquals("<b>日本</b>", text.body());
        assertEquals("text/html;charset=UTF-8", header(get("/html"), "Content-Type"));
        assertEquals("application/octet-stream", header(get("/bytes"), "Content-Type"));
        assertEquals("line\n".repeat(10_000), get("/stream").body());
        assertEquals("RAW", post("/upper", "text/plain", "raw").body());
        var raw = get("/raw");
        assertEquals("raw", raw.body());
        assertEquals("yes", header(raw, "X-Agent"));
        var deleted = send("DELETE", "/users/1", null);
        assertEquals(204, deleted.statusCode());
        assertEquals("", deleted.body());
    }

    @Test
    void convertsParameters() throws Exception {
        assertEquals("DARK_BLUE 2026-01-02 [1, 2] null",
                get("/convert?color=dark-blue&date=2026-01-02&ids=1&ids=2&missing=").body());
        assertEquals("null 2026-01-02 [1, 2] 3", get("/convert?date=2026-01-02&ids=1,2&missing=3").body());
        String expected = "{\"q\":\"x\",\"page\":2,\"tags\":[\"a\",\"b\"]}";
        assertEquals(expected, get("/search?q=x&page=2&tags=a&tags=b").body());
        assertEquals(expected, post("/search?q=x", "application/x-www-form-urlencoded", "page=2&tags=a&tags=b").body());
    }

    @Test
    void suppliesParametersWithCustomResolvers() throws Exception {
        // The client cannot replace the values with parameters of the same names
        assertEquals("User[id=5, name=current] 5 n",
                get("/current-user?id=1&name=n&user=x", "X-User-Id", "5").body());
        assertEquals(400, get("/current-user", "X-User-Id", "10").statusCode());
        assertEquals(401, get("/current-user?id=1&name=n").statusCode());
    }

    @Test
    void readsAttributesOfTheRequest() throws Exception {
        assertEquals("yes null Optional.empty", get("/attributes?missing=x").body());
        assertEquals(400, get("/missing-attribute?missing=x").statusCode());
    }

    @ParameterizedTest
    @CsvSource({
        "GET, /nothing, 404", "GET, /users/, 404", "PUT, /users/1, 405", "GET, /users/abc, 400",
        "GET, /users?page=x, 400", "GET, /users?page=0, 400", "GET, /convert?ids=1, 400", "GET, /search?page=x, 400",
        "GET, /fail/conflict, 409", "GET, /fail/status, 410", "GET, /fail/other, 500", "GET, /users/%2e%2e/text, 400",
        "GET, /text?a=%ff, 200", "GET, /users?a=%ff, 400",
    })
    void respondsWithErrors(String method, String path, int status) throws Exception {
        var response = send(method, path, null);
        assertEquals(status, response.statusCode());
        if (status >= 400) {
            Map<?, ?> body = new JsonMapper().readValue(response.body(), Map.class);
            assertEquals(List.of("timestamp", "status", "error", "path"), List.copyOf(body.keySet()));
            assertEquals(status, body.get("status"));
        }
    }

    @Test
    void handlesExceptions() throws Exception {
        var local = get("/users/0");
        assertEquals(404, local.statusCode());
        assertEquals("{\"missing\":\"user 0\"}", local.body());
        var advice = get("/fail/advice");
        assertEquals(502, advice.statusCode());
        assertEquals("{\"handled\":\"io\"}", advice.body());
        assertEquals(403, get("/users/1", "X-Allowed", "no").statusCode());
    }

    @ParameterizedTest
    @CsvSource({
        "/users/1, no, 403,", "/users/1, late, 403, get", "/nothing, yes, 404,", "/users/abc, yes, 400, get",
        "/users/0, yes, 404, get", "/fail/advice, yes, 502,", "/fail/other, yes, 500,",
        "/fail-with-headers, yes, 500,",
    })
    void keepsHeadersOfFiltersAndInterceptorsInErrors(String path, String allowed, int status, String handler)
            throws Exception {
        var response = get(path, "X-Allowed", allowed);
        assertEquals(status, response.statusCode());
        assertEquals(List.of("yes"), response.headers().allValues("X-Filter"));
        assertEquals(List.of("a=1", "b=2"), response.headers().allValues("Set-Cookie"));
        assertEquals(handler, header(response, "X-Handler"));
        assertEquals("application/json", header(response, "Content-Type"));
        assertNull(header(response, "X-Controller"), "The controller has failed");
        assertInstanceOf(Map.class, new JsonMapper().readValue(response.body(), Map.class));
    }

    @Test
    void negotiatesMethodsAndTypes() throws Exception {
        assertEquals("GET, HEAD, DELETE, OPTIONS", header(send("PUT", "/users/1", null), "Allow"));
        var options = send("OPTIONS", "/users/1", null);
        assertEquals(200, options.statusCode());
        assertEquals("GET, HEAD, DELETE, OPTIONS", header(options, "Allow"));
        var head = send("HEAD", "/users/1", null);
        assertEquals("22", header(head, "Content-Length"));
        assertEquals("", head.body());
        assertEquals(406, get("/users/1", "Accept", "text/html").statusCode());
        assertEquals(406, get("/html", "Accept", "application/json").statusCode());
        assertEquals(200, get("/users/1", "Accept", "text/html;q=0.9, application/*;q=0.5").statusCode());
    }

    @Test
    void servesHttps(@TempDir Path directory) throws Exception {
        Path keyStore = directory.resolve("test.p12");
        var keytool = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", "test", "-keyalg", "EC", "-dname", "CN=localhost", "-ext", "san=dns:localhost",
                "-storetype", "PKCS12", "-storepass", "secret", "-keystore", keyStore.toString())
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        assertTrue(keytool.waitFor(20, TimeUnit.SECONDS) && keytool.exitValue() == 0);
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(KeyStore.getInstance(keyStore.toFile(), "secret".toCharArray()));
        var ssl = SSLContext.getInstance("TLS");
        ssl.init(null, trust.getTrustManagers(), null);
        try (var secured = SummarApplication.run(WebApplication.class, "--server.port=0",
                        "--server.ssl.key-store=" + keyStore, "--server.ssl.key-store-password=secret",
                        "--server.error.include-message=always");
                var secureClient = HttpClient.newBuilder().sslContext(ssl).build()) {
            String base = "https://localhost:" + secured.getBean(WebServer.class).getPort();
            for (int i = 0; i < 3; i++) {
                assertEquals("raw", secureClient.send(HttpRequest.newBuilder(URI.create(base + "/raw")).build(),
                        HttpResponse.BodyHandlers.ofString()).body());
            }
            assertTrue(secureClient.send(HttpRequest.newBuilder(URI.create(base + "/fail/status")).build(),
                    HttpResponse.BodyHandlers.ofString()).body().contains("\"message\":\"it is gone\""));
        }
    }

    @Test
    void clearsTheLogContextAfterEachRequest() throws Exception {
        assertEquals("{requestId=r-1}", get("/log-context", "X-Request-Id", "r-1").body());
        // Without a value of its own, on the same connection
        assertEquals("{}", get("/log-context").body());
    }

    @Test
    void logsFailuresWithTheRequest() throws Exception {
        var output = new ByteArrayOutputStream();
        PrintStream original = System.out;
        System.setOut(new PrintStream(output, false, StandardCharsets.UTF_8));
        try {
            assertEquals(500, get("/fail/other", "X-Request-Id", "failing").statusCode());
            assertThrows(java.io.IOException.class, () -> get("/fail-late", "X-Request-Id", "late"));
        } finally {
            System.setOut(original);
        }
        String log = output.toString(StandardCharsets.UTF_8);
        assertTrue(log.contains("Request GET /fail/other failed requestId=failing\n"), log);
        assertTrue(log.contains("Request handler failed requestId=late\n"), log);
    }
}
