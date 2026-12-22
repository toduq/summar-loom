package dev.todaka.summarloom.redis;

import static org.junit.jupiter.api.Assertions.*;

import dev.todaka.summarloom.context.SummarApplication;
import dev.todaka.summarloom.redis.RedisProperties.Pool;
import dev.todaka.summarloom.redis.RedisProperties.Ssl;
import dev.todaka.summarloom.redis.RedisProperties.VerifyMode;
import dev.todaka.summarloom.redis.sample.ShopApplication;
import dev.todaka.summarloom.redis.sample.StockService;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "SUMMAR_REDIS_TEST_PORT", matches = ".+")
class StandaloneRedisTest extends RedisOperationsTest {

    private static final String PORT = System.getenv("SUMMAR_REDIS_TEST_PORT");
    private static final String CA = System.getenv("SUMMAR_REDIS_TEST_CA");

    private static String url() {
        return "redis://test:secret@127.0.0.1:" + PORT + "/2";
    }

    @Override
    RedisProperties properties() {
        return RedisProperties.ofUrl(url());
    }

    private static RedisProperties tls(String host, String ca, VerifyMode mode) {
        return new RedisProperties(null, host, Integer.parseInt(PORT) + 1000, null, "secret", 0, "tls-client",
                Duration.ofSeconds(10), Duration.ofSeconds(5), new Ssl(true, ca, mode), null, null);
    }

    private static void ping(RedisProperties properties) {
        try (var factory = new RedisConnectionFactory(properties)) {
            assertEquals("PONG", new StringRedisTemplate(factory).execute("PING", List.of()));
        }
    }

    @Test
    void encryptsConnections() {
        ping(tls("localhost", CA, VerifyMode.FULL));
        ping(tls("127.0.0.2", CA, VerifyMode.CA));
        ping(tls("127.0.0.2", null, VerifyMode.NONE));
        assertThrows(RedisConnectionFailureException.class, () -> ping(tls("127.0.0.2", CA, VerifyMode.FULL)));
        assertThrows(RedisConnectionFailureException.class, () -> ping(tls("localhost", null, VerifyMode.FULL)));
        assertThrows(RedisConnectionFailureException.class, () -> ping(tls("localhost", null, VerifyMode.CA)));
    }

    @Test
    void checksCredentials() {
        assertCode("WRONGPASS", () -> ping(RedisProperties.ofUrl("redis://test:wrong@127.0.0.1:" + PORT)));
        assertCode("NOAUTH", () -> ping(RedisProperties.ofUrl("redis://127.0.0.1:" + PORT)));
        ping(RedisProperties.ofUrl("redis://:secret@127.0.0.1:" + PORT));
        assertCode("ERR", () -> ping(RedisProperties.ofUrl("redis://:secret@127.0.0.1:" + PORT + "/999")));
        assertThrows(RedisConnectionFailureException.class, () -> ping(RedisProperties.ofUrl("redis://127.0.0.1:1")));
    }

    @Test
    void usesTheDatabase() {
        template.opsForValue().set(key("a"), "1");
        try (var other = new RedisConnectionFactory(RedisProperties.ofUrl("redis://:secret@127.0.0.1:" + PORT + "/3"))) {
            assertFalse(new StringRedisTemplate(other).hasKey(key("a")));
        }
    }

    @Test
    void limitsTheTimeOfCommandsAndOfWaiting() {
        var slow = new RedisProperties(url(), null, 0, null, null, 0, null, Duration.ofMillis(300), Duration.ofSeconds(5),
                null, new Pool(1, Duration.ofMillis(200)), null);
        try (var limited = new RedisConnectionFactory(slow)) {
            var limitedTemplate = new StringRedisTemplate(limited);
            // Blocks only this connection
            var e = assertThrows(RedisCommandTimeoutException.class,
                    () -> limitedTemplate.execute("BLPOP", List.of(key("none")), 2));
            assertTrue(e.getMessage().contains("may have run"), e.getMessage());
            assertEquals("PONG", limitedTemplate.execute("PING", List.of()));
            limitedTemplate.execute(operations -> {
                operations.watch(key("a"));
                assertThrows(RedisConnectionFailureException.class, () -> limitedTemplate.hasKey(key("a")));
                return null;
            });
            assertFalse(limitedTemplate.hasKey(key("a")));
        }
    }

    @Test
    void replacesConnectionsThatTheServerHasClosed() throws Exception {
        template.opsForValue().set(key("a"), "1");
        try (var other = new RedisConnectionFactory(properties())) {
            new StringRedisTemplate(other).execute("ACL", List.of(), "WHOAMI");
            other.executor().execute(Command.of("CLIENT", "KILL", "TYPE", "normal", "SKIPME", "yes"));
        }
        // The pool checks only connections that were unused for a moment
        Thread.sleep(1500);
        assertEquals("1", template.opsForValue().get(key("a")));
    }

    @Test
    void worksInAnApplication() {
        try (var context = SummarApplication.run(ShopApplication.class, "--summar.data.redis.url=" + url(),
                "--summar.data.redis.pool.max-active=2", "--summar.data.redis.client-name=shop")) {
            var service = context.getBean(StockService.class);
            service.add(key("apple"), 2);
            assertTrue(service.take(key("apple")));
            assertTrue(service.take(key("apple")));
            assertFalse(service.take(key("apple")));
        }
    }
}
