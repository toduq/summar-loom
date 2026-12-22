package dev.todaka.summarloom.json;

import static org.junit.jupiter.api.Assertions.*;

import dev.todaka.summarloom.core.Types;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class JsonMapperTest {

    enum Role { ADMIN, USER }

    record Address(String city) {}

    record User(long id, String name, Role role, List<Address> addresses, Optional<String> note) {}

    record Page<T>(List<T> items, int total) {}

    record Renamed(@JsonProperty("user_name") String userName, @JsonIgnore String secret) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Sparse(String a, Optional<String> b, String c) {}

    public static class Bean {
        private String zebra;
        private boolean active;
        private int count = 7;

        public String getZebra() { return zebra; }
        public void setZebra(String zebra) { this.zebra = zebra; }
        public boolean isActive() { return active; }
        public void setActive(boolean active) { this.active = active; }
        public int getCount() { return count; }
        public void setCount(int count) { this.count = count; }
    }

    private final JsonMapper mapper = new JsonMapper();

    @Test
    void roundTripsRecords() {
        var user = new User(1, "a\"\\\n\u0001日本😀", Role.ADMIN, List.of(new Address("Tokyo")), Optional.of("x"));
        String json = mapper.writeValueAsString(user);
        assertEquals("""
                {"id":1,"name":"a\\"\\\\\\n\\u0001日本😀","role":"ADMIN","addresses":[{"city":"Tokyo"}],"note":"x"}""", json);
        assertEquals(user, mapper.readValue(json, User.class));
        assertEquals(user, mapper.readValue(mapper.writeValueAsBytes(user), User.class));
    }

    @Test
    void missingAndUnknownProperties() {
        assertEquals(new User(0, null, null, null, Optional.empty()), mapper.readValue("{\"other\":[1]}", User.class));
    }

    @Test
    void resolvesTypeArguments() {
        var page = mapper.readValue("{\"items\":[{\"city\":\"Osaka\"}],\"total\":1}",
                Types.parameterized(Page.class, Address.class));
        assertEquals(new Page<>(List.of(new Address("Osaka")), 1), page);
    }

    @Test
    void javaBeansKeepDefaultsAndDeclarationOrder() {
        Bean bean = mapper.readValue("{\"active\":true,\"zebra\":\"z\"}", Bean.class);
        assertEquals("{\"zebra\":\"z\",\"active\":true,\"count\":7}", mapper.writeValueAsString(bean));
    }

    @Test
    void annotations() {
        assertEquals("{\"user_name\":\"a\"}", mapper.writeValueAsString(new Renamed("a", "s")));
        assertEquals(new Renamed("a", null), mapper.readValue("{\"user_name\":\"a\",\"secret\":\"s\"}", Renamed.class));
        assertEquals("{\"c\":\"c\"}", mapper.writeValueAsString(new Sparse(null, Optional.empty(), "c")));
    }

    @Test
    void scalars() {
        var uuid = UUID.randomUUID();
        assertEquals(uuid, mapper.readValue('"' + uuid.toString() + '"', UUID.class));
        assertEquals("[\"2026-01-02\",\"2026-01-02T03:04:05Z\"]", mapper.writeValueAsString(
                List.of(LocalDate.of(2026, 1, 2), Instant.parse("2026-01-02T03:04:05Z"))));
        assertEquals(new BigDecimal("0.10"), mapper.readValue("0.10", BigDecimal.class));
        assertArrayEquals(new int[] {1, 2}, mapper.readValue("[1,2]", int[].class));
        assertEquals("\"AQI=\"", mapper.writeValueAsString(new byte[] {1, 2}));
        assertEquals(1000, mapper.readValue("1e3", int.class));
    }

    @Test
    void untypedValues() {
        assertEquals(Map.of("a", List.of(1, 5_000_000_000L, 1.5, true, "x")),
                mapper.readValue("{\"a\":[1,5000000000,1.5,true,\"x\"]}", Object.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "{", "[1,]", "{\"a\":1,}", "01", "1.", ".5", "+1", "1e", "nul", "truex", "\"\t\"", "\"\\x\"",
            "\"\\u12g4\"", "\"abc", "[1 2]", "{a:1}", "'a'", "1 2", "NaN", "\"\\u\uff11234\"", "1e99999999999"})
    void rejectsMalformedInput(String json) {
        assertThrows(JsonException.class, () -> mapper.readTree(json));
    }

    @Test
    void rejectsTypeMismatches() {
        var e = assertThrows(JsonException.class,
                () -> mapper.readValue("{\"addresses\":[{\"city\":1}]}", User.class));
        assertEquals("addresses[0].city: Cannot read String from number", e.getMessage());
        for (String json : List.of("1.5", "3000000000", "\"1\"", "{}", "1e1000000000", "1e-1000000000")) {
            assertThrows(JsonException.class, () -> mapper.readValue(json, int.class), json);
        }
        assertThrows(JsonException.class, () -> mapper.readValue("{}", LocalDate.class));
        assertThrows(JsonException.class, () -> mapper.readValue("\"OTHER\"", Role.class));
        assertThrows(JsonException.class, () -> mapper.readValue(new byte[] {'"', (byte) 0xff, '"'}, String.class));
    }

    @Test
    void limitsDepth() {
        assertThrows(JsonException.class, () -> mapper.readTree("[".repeat(100_000)));
        assertDoesNotThrow(() -> mapper.readTree("[".repeat(500) + "]".repeat(500)));
        var cycle = new java.util.ArrayList<Object>();
        cycle.add(cycle);
        assertThrows(JsonException.class, () -> mapper.writeValueAsString(cycle));
    }

    @Test
    void refusesToExposeJdkInternals() {
        assertThrows(JsonException.class, () -> mapper.writeValueAsString(new Thread()));
        assertThrows(JsonException.class, () -> mapper.writeValueAsString(new Object()));
    }

    @Test
    void survivesRandomMutations() {
        var random = new Random(42);
        String seed = mapper.writeValueAsString(
                new User(-12, "a\\u0041\"", Role.USER, List.of(new Address("x")), Optional.of("1.5e3")));
        for (int i = 0; i < 50_000; i++) {
            var mutated = new StringBuilder(seed);
            for (int j = random.nextInt(4); j >= 0; j--) {
                mutated.setCharAt(random.nextInt(seed.length()), "{}[]\",:\\u0e-.tfn \n".charAt(random.nextInt(18)));
            }
            try {
                JsonValue tree = mapper.readTree(mutated.toString());
                assertEquals(tree, mapper.readTree(mapper.writeValueAsString(tree)));
                mapper.readValue(mutated.toString(), User.class);
            } catch (JsonException _) {
                // The only acceptable failure
            }
        }
    }
}
