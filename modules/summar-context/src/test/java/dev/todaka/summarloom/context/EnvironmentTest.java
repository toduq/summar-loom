package dev.todaka.summarloom.context;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class EnvironmentTest {

    @TempDir
    Path directory;

    private StandardEnvironment environment(Map<String, String> variables, String... arguments) {
        return new StandardEnvironment(ClassLoader.getPlatformClassLoader(), List.of(arguments), variables, directory,
                Map.of("app.default", "d", "app.name", "default"));
    }

    @Test
    void sourcesHaveTheExpectedPrecedence() throws Exception {
        Files.writeString(directory.resolve("application.yml"), """
                app:
                  name: yml
                  a: yml
                  b: yml
                  c: yml
                  d: yml
                """);
        Files.writeString(directory.resolve("application.properties"), "app.b=properties\napp.c=p\napp.d=p");
        Files.writeString(directory.resolve("application-dev.yml"), "app: {}\napp.c: dev\napp.d: dev\napp.e: dev");
        var environment = environment(Map.of("APP_D", "variable", "APP_E", "variable", "SUMMAR_PROFILES_ACTIVE", "dev"),
                "--app.e=argument", "other");
        assertEquals(List.of("dev"), environment.getActiveProfiles());
        assertEquals("d", environment.getProperty("app.default"));
        assertEquals("yml", environment.getProperty("app.name"));
        assertEquals("yml", environment.getProperty("app.a"));
        assertEquals("properties", environment.getProperty("app.b"));
        assertEquals("dev", environment.getProperty("app.c"));
        assertEquals("variable", environment.getProperty("app.d"));
        assertEquals("argument", environment.getProperty("app.e"));
        assertNull(environment.getProperty("app.f"));
    }

    @Test
    void documentsCanDependOnProfiles() throws Exception {
        Files.writeString(directory.resolve("application.yml"), """
                app.name: base
                ---
                summar.config.activate.on-profile: prod
                app.name: prod
                ---
                summar.config.activate.on-profile: "!prod"
                app.debug: true
                """);
        assertEquals("base", environment(Map.of()).getProperty("app.name"));
        assertEquals("true", environment(Map.of()).getProperty("app.debug"));
        var prod = environment(Map.of(), "--summar.profiles.active=prod");
        assertEquals("prod", prod.getProperty("app.name"));
        assertNull(prod.getProperty("app.debug"));
    }

    @Test
    void resolvesPlaceholders() {
        var environment = environment(Map.of(), "--host=h", "--url=http://${host}:${port:80}/${x:${host}}", "--a=${b}", "--b=${a}");
        assertEquals("http://h:80/h", environment.getProperty("url"));
        assertEquals("no placeholder: $ {", environment.resolvePlaceholders("no placeholder: $ {"));
        assertThrows(IllegalArgumentException.class, () -> environment.resolvePlaceholders("${missing}"));
        assertThrows(IllegalArgumentException.class, () -> environment.getProperty("a"));
    }

    enum Level { LOW, VERY_HIGH }

    record Server(String host, int port) {}

    record Settings(String name, @DefaultValue("5s") Duration timeout, DataSize maxSize, Level level, int count,
            List<String> tags, List<Server> servers, Map<String, String> labels, Map<String, Server> named,
            Optional<Integer> limit, Server missing) {}

    public static class MutableSettings {
        private String name = "initial";
        private Nested nested = new Nested();

        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public Nested getNested() { return nested; }
        public void setNested(Nested nested) { this.nested = nested; }

        public static class Nested {
            private int a = 1;
            private int b = 2;

            public int getA() { return a; }
            public void setA(int a) { this.a = a; }
            public int getB() { return b; }
            public void setB(int b) { this.b = b; }
        }
    }

    @Test
    void bindsRecords() throws Exception {
        Files.writeString(directory.resolve("application.yml"), """
                app:
                  name: ${user-name:x}
                  max-size: 2MB
                  level: very-high
                  tags: [a, "b,c"]
                  servers:
                  - host: h1
                    port: 1
                  - host: h2
                  labels:
                    Some.Key: v1
                    other: v2
                  named:
                    first-one: { }
                    second:
                      host: h3
                """.replace("{ }", "{}"));
        var environment = environment(Map.of("APP_COUNT", "3", "APP_SERVERS_0_HOST", "ignored"), "--app.tags=x, y");
        // The variable defines another list, which replaces the one in the file
        var settings = environment.binder().bind("app", Settings.class);
        assertEquals("x", settings.name());
        assertEquals(Duration.ofSeconds(5), settings.timeout());
        assertEquals(2 * 1024 * 1024, settings.maxSize().toBytes());
        assertEquals(Level.VERY_HIGH, settings.level());
        assertEquals(3, settings.count());
        assertEquals(List.of("x", "y"), settings.tags());
        assertEquals(List.of(new Server("ignored", 0)), settings.servers());
        assertEquals(Map.of("Some.Key", "v1", "other", "v2"), settings.labels());
        assertEquals(new Server("h3", 0), settings.named().get("second"));
        assertEquals(Optional.empty(), settings.limit());
        assertNull(settings.missing());
        assertEquals(List.of(new Server("h1", 1), new Server("h2", 0)),
                environment(Map.of()).binder().bind("app", Settings.class).servers());
    }

    @Test
    void bindsJavaBeansAndKeepsTheirDefaults() {
        var settings = environment(Map.of(), "--m.nested.b=5").binder().bind("m", MutableSettings.class);
        assertEquals("initial", settings.getName());
        assertEquals(1, settings.getNested().getA());
        assertEquals(5, settings.getNested().getB());
    }

    @Test
    void reportsTheInvalidPropertyWithoutItsValue() {
        var e = assertThrows(BindException.class,
                () -> environment(Map.of(), "--app.count=secret").binder().bind("app", Settings.class));
        assertEquals("app.count", e.getProperty());
        assertFalse(e.getMessage().contains("secret"));
    }

    @Test
    void parsesYaml() {
        var documents = YamlParser.parse("test", """
                # comment
                a:   # comment
                  b: "x # y\\n"   # comment
                  'c d': 'it''s'
                  url: http://host:80/#f
                  empty:
                  none: ~
                list:
                  - one
                  - k: 1
                    l:
                      - x
                      - - nested
                  -
                    m: 2
                text: |
                  line 1
                    line 2

                  # not a comment
                folded: >-
                  a
                  b

                  c
                flow: [ 1, 'a, b', "]" ]
                """);
        assertEquals(1, documents.size());
        var expected = new java.util.LinkedHashMap<String, String>();
        expected.put("a.b", "x # y\n");
        expected.put("a.c d", "it's");
        expected.put("a.url", "http://host:80/#f");
        expected.put("a.empty", "");
        expected.put("a.none", "");
        expected.put("list[0]", "one");
        expected.put("list[1].k", "1");
        expected.put("list[1].l[0]", "x");
        expected.put("list[1].l[1][0]", "nested");
        expected.put("list[2].m", "2");
        expected.put("text", "line 1\n  line 2\n\n# not a comment\n");
        expected.put("folded", "a b\nc");
        expected.put("flow[0]", "1");
        expected.put("flow[1]", "a, b");
        expected.put("flow[2]", "]");
        assertEquals(expected, documents.getFirst());
    }

    @ParameterizedTest
    @ValueSource(strings = {"a: &x 1", "a: *x", "a: {b: 1}", "a: !!str 1", "a: 1\na: 2", "a:\n\tb: 1", "a: 1\n  b: 2", "a",
            "- a", "a: [1", "a: \"x", "a:\n    b: 1\n  c: 2", "a: [[1]]", "a: 'it's'"})
    void rejectsUnsupportedYaml(String text) {
        assertThrows(IllegalArgumentException.class, () -> YamlParser.parse("test", text));
    }

    @Test
    void convertsText() {
        assertEquals(Duration.ofMillis(500), ConversionService.convert("500", Duration.class));
        assertEquals(Duration.ofMinutes(90), ConversionService.convert("PT1H30M", Duration.class));
        assertEquals(true, ConversionService.convert("on", boolean.class));
        assertArrayEquals(new int[] {1, 2}, (int[]) ConversionService.convert("1, 2", int[].class));
        assertEquals(Set.of(), ConversionService.convert("", Set.class));
        assertThrows(IllegalArgumentException.class, () -> ConversionService.convert("x", int.class));
        assertThrows(IllegalArgumentException.class, () -> ConversionService.convert("x", Thread.class));
    }
}
