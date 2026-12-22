package dev.todaka.summarloom.logging;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class LoggerTest {

    private static final Supplier<String> UNUSED = () -> fail("The message must not be created");

    private final Logger log = LoggerFactory.getLogger("com.example.Shop");
    private final ByteArrayOutputStream output = new ByteArrayOutputStream();
    private final PrintStream original = System.out;

    @BeforeEach
    void capture() {
        System.setOut(new PrintStream(output, false, StandardCharsets.UTF_8));
    }

    @AfterEach
    void restore() {
        System.setOut(original);
        LoggingSystem.configure(Map.of(), LogFormat.TEXT);
        MDC.clear();
    }

    /** Returns what was written since the last call, without the timestamps. */
    private String written() {
        String text = output.toString(StandardCharsets.UTF_8);
        output.reset();
        return text.replaceAll("(?m)^\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d\\.\\d{3}(Z|[+-]\\d\\d:\\d\\d) ", "")
                .replaceAll("\"@timestamp\":\"\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d\\.\\d{3}Z\",", "")
                .replace("[" + Thread.currentThread().getName() + "]", "[t]")
                .replace("\"" + Thread.currentThread().getName() + "\"", "\"t\"");
    }

    @Test
    void writesMessagesAndExceptions() {
        log.info("text");
        assertEquals("INFO  [t] com.example.Shop : text\n", written());
        log.warn(() -> "supplied");
        assertEquals("WARN  [t] com.example.Shop : supplied\n", written());
        log.error("failed", new IllegalStateException("reason"));
        String text = written();
        assertTrue(text.startsWith("ERROR [t] com.example.Shop : failed\njava.lang.IllegalStateException: reason\n"), text);
        assertTrue(text.contains("LoggerTest.java"), text);
        log.error(() -> "failed", new IllegalStateException("reason"));
        assertTrue(written().contains("IllegalStateException: reason"));
        log.info((String) null);
        assertEquals("INFO  [t] com.example.Shop : null\n", written());
    }

    @Test
    void doesNotCreateDisabledMessages() {
        log.debug(UNUSED);
        log.debug(UNUSED, new Exception());
        log.trace("text");
        log.atDebug().addKeyValue("a", 1).setCause(new Exception()).log(UNUSED);
        assertEquals("", written());
    }

    @Test
    void survivesFailingSuppliers() {
        log.info(() -> {
            throw new IllegalStateException("broken");
        });
        String text = written();
        assertTrue(text.contains("Cannot create the log message\njava.lang.IllegalStateException: broken"), text);
        log.info(() -> {
            throw new IllegalStateException("broken");
        }, new RuntimeException("original"));
        text = written();
        assertTrue(text.contains("java.lang.IllegalStateException\njava.lang.RuntimeException: original"), text);
    }

    @Test
    void usesTheMostSpecificLevel() {
        var nested = LoggerFactory.getLogger("com.example.Shop$Cart");
        var similar = LoggerFactory.getLogger("com.example.Shopping");
        LoggingSystem.configure(Map.of("ROOT", Level.ERROR, "com.example", Level.WARN, "com.example.Shop", Level.DEBUG),
                LogFormat.TEXT);
        assertTrue(log.isEnabled(Level.DEBUG));
        assertFalse(log.isEnabled(Level.TRACE));
        assertTrue(nested.isEnabled(Level.DEBUG));
        assertTrue(similar.isEnabled(Level.WARN));
        assertFalse(similar.isEnabled(Level.INFO));
        assertFalse(LoggerFactory.getLogger("org.other").isEnabled(Level.WARN));
        assertSame(log, LoggerFactory.getLogger("com.example.Shop"));

        LoggingSystem.configure(Map.of("root", Level.OFF), LogFormat.TEXT);
        assertFalse(log.isEnabled(Level.ERROR));
        assertFalse(log.isEnabled(Level.OFF));
    }

    @Test
    void addsTheContextOfTheThread() throws Exception {
        MDC.put("requestId", "r1");
        try (var _ = MDC.putCloseable("user", "a b")) {
            log.info("text");
            assertEquals("INFO  [t] com.example.Shop : text requestId=r1 user=\"a b\"\n", written());
            try (var _ = MDC.putCloseable("user", "c")) {
                assertEquals("c", MDC.get("user"));
            }
            assertEquals("a b", MDC.get("user"));
        }
        assertEquals(Map.of("requestId", "r1"), MDC.getCopyOfContextMap());

        var context = MDC.getCopyOfContextMap();
        var inherited = new AtomicReference<String>();
        var passed = new AtomicReference<String>();
        Thread.ofVirtual().start(() -> {
            inherited.set(MDC.get("requestId"));
            MDC.setContextMap(context);
            passed.set(MDC.get("requestId"));
            MDC.clear();
        }).join();
        assertNull(inherited.get());
        assertEquals("r1", passed.get());
        assertEquals("r1", MDC.get("requestId"));

        MDC.remove("requestId");
        log.info("text");
        assertEquals("INFO  [t] com.example.Shop : text\n", written());
    }

    @Test
    void writesLogstashJson() {
        LoggingSystem.configure(Map.of(), LogFormat.LOGSTASH);
        MDC.put("requestId", "r1");
        MDC.put("level", "forged");
        log.atInfo().addKeyValue("count", 3).addKeyValue("tags", List.of("a", true)).addKeyValue("none", null)
                .log("a \"b\"\n\u0001日本");
        assertEquals("{\"@version\":\"1\",\"message\":\"a \\\"b\\\"\\n\\u0001日本\",\"logger_name\":\"com.example.Shop\","
                + "\"thread_name\":\"t\",\"level\":\"INFO\",\"level_value\":20000,\"requestId\":\"r1\","
                + "\"level_\":\"forged\",\"count\":3,\"tags\":[\"a\",true],\"none\":null}\n", written());
        log.error("x", new IllegalStateException("reason"));
        String text = written();
        assertTrue(text.contains("\"stack_trace\":\"java.lang.IllegalStateException: reason\\n\\tat "), text);
        assertEquals(1, text.lines().count());
    }

    @Test
    void writesEcsJson() {
        LoggingSystem.configure(Map.of(), LogFormat.ECS);
        MDC.put("requestId", "r1");
        log.info("text");
        assertEquals("{\"log\":{\"level\":\"INFO\",\"logger\":\"com.example.Shop\"},\"process\":{\"pid\":"
                + ProcessHandle.current().pid() + ",\"thread\":{\"name\":\"t\"}},\"message\":\"text\","
                + "\"ecs\":{\"version\":\"8.11\"},\"requestId\":\"r1\"}\n", written());
        log.error("x", new IllegalStateException("reason"));
        String text = written();
        assertTrue(text.contains("\"error\":{\"type\":\"java.lang.IllegalStateException\",\"stack_trace\":\""), text);
        assertTrue(text.contains("\"message\":\"reason\"}"), text);
    }

    @Test
    void inputCannotImitateOtherMessages() {
        log.atInfo().addKeyValue("k", "v\nERROR forged").setCause(new Exception("e\r\nERROR forged"))
                .log("m\nERROR forged\r\u001b[31m");
        String text = written();
        assertTrue(text.lines().noneMatch(line -> line.startsWith("ERROR")), text);
        assertTrue(text.contains("forged\\u000d\\u001b[31m k=\"v\\nERROR forged\"\n"), text);
    }

    @Test
    void acceptsEveryAttribute() {
        var circular = new ArrayList<Object>();
        circular.add(circular);
        var broken = new Object() {
            @Override
            public String toString() {
                throw new UnsupportedOperationException();
            }
        };
        log.atInfo().addKeyValue("circular", circular).addKeyValue("broken", broken)
                .addKeyValue("nan", Double.NaN).addKeyValue("ints", new int[] {1, 2})
                .addKeyValue("map", Map.of("k", 1.5)).addKeyValue("path", java.nio.file.Path.of("a")).log("x");
        String text = written();
        assertTrue(text.contains("\"...\""), text);
        assertTrue(text.contains(" broken=\"(java.lang.UnsupportedOperationException)\" nan=\"NaN\" ints=[1,2]"
                + " map={\"k\":1.5} path=\"a\"\n"), text);

        log.error("x", new RuntimeException() {
            @Override
            public String getMessage() {
                throw new UnsupportedOperationException();
            }
        });
        assertTrue(written().contains("no stack trace"));
    }

    @Test
    void receivesMessagesOfTheSystemLogger() {
        System.Logger system = System.getLogger("com.example.System");
        MDC.put("requestId", "r1");
        system.log(System.Logger.Level.WARNING, "it''s {0}", "formatted");
        assertEquals("WARN  [t] com.example.System : it's formatted requestId=r1\n", written());
        system.log(System.Logger.Level.INFO, "it's {0}");
        assertEquals("INFO  [t] com.example.System : it's {0} requestId=r1\n", written());
        system.log(System.Logger.Level.ERROR, "failed", new IllegalStateException("reason"));
        assertTrue(written().contains("IllegalStateException: reason"));
        system.log(System.Logger.Level.DEBUG, UNUSED);
        assertFalse(system.isLoggable(System.Logger.Level.DEBUG));
        assertEquals("", written());
        LoggingSystem.configure(Map.of("com.example", Level.DEBUG), LogFormat.TEXT);
        assertTrue(system.isLoggable(System.Logger.Level.DEBUG));
    }
}
