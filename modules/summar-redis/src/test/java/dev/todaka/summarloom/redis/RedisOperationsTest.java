package dev.todaka.summarloom.redis;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Everything that works the same with a single server and a cluster. Runs against real servers, which
 * src/test/docker/servers.sh starts. Needs these environment variables:
 *
 * <ul>
 *   <li>SUMMAR_REDIS_TEST_PORT, the port of the single server
 *   <li>SUMMAR_REDIS_TEST_CLUSTER_PORT, the first port of the cluster
 *   <li>SUMMAR_REDIS_TEST_CA, the path of the file ca.pem that certificates.sh has created
 * </ul>
 */
@Timeout(60)
abstract class RedisOperationsTest {

    /** Changes with every test, so that tests cannot disturb each other. The part in braces selects the slot. */
    protected String prefix;
    protected RedisConnectionFactory factory;
    protected StringRedisTemplate template;

    abstract RedisProperties properties();

    @BeforeEach
    void open() {
        prefix = "{" + Long.toHexString(new Random().nextLong()) + "}:";
        factory = new RedisConnectionFactory(properties());
        template = new StringRedisTemplate(factory);
    }

    @AfterEach
    void close() {
        factory.close();
    }

    protected String key(String name) {
        return prefix + name;
    }

    /** Returns keys that belong to many slots. */
    protected List<String> scattered(int count) {
        return IntStream.range(0, count).mapToObj(i -> "scattered:" + prefix.substring(1, prefix.length() - 2) + ":" + i)
                .toList();
    }

    protected static void assertCode(String code, org.junit.jupiter.api.function.Executable executable) {
        assertEquals(code, assertThrows(RedisCommandException.class, executable).getCode());
    }

    @Test
    void values() {
        var values = template.opsForValue();
        assertNull(values.get(key("a")));
        values.set(key("a"), "größe\r\n\0");
        assertEquals("größe\r\n\0", values.get(key("a")));
        values.set(key("empty"), "");
        assertEquals("", values.get(key("empty")));
        assertFalse(values.setIfAbsent(key("a"), "x"));
        assertTrue(values.setIfAbsent(key("b"), "x", Duration.ofMinutes(1)));
        assertFalse(values.setIfPresent(key("c"), "x"));
        assertTrue(values.setIfPresent(key("b"), "y"));
        assertTrue(values.setIfPresent(key("b"), "y", Duration.ofMinutes(1)));
        assertEquals("y", values.getAndSet(key("b"), "z"));
        assertEquals("z", values.getAndExpire(key("b"), Duration.ofMinutes(1)));
        assertTrue(template.getExpire(key("b")) > 50);
        assertEquals("z", values.getAndPersist(key("b")));
        assertEquals(-1, template.getExpire(key("b")));
        assertEquals("z", values.getAndDelete(key("b")));
        assertNull(values.getAndDelete(key("b")));
        assertEquals(1, values.increment(key("n")));
        assertEquals(11, values.increment(key("n"), 10));
        assertEquals(10, values.decrement(key("n")));
        assertEquals(5, values.decrement(key("n"), 5));
        assertEquals(5.5, values.increment(key("n"), 0.5));
        assertEquals(3, values.append(key("s"), "abc"));
        assertEquals(3, values.size(key("s")));
        assertCode("ERR", () -> values.increment(key("s")));
        assertThrows(IllegalArgumentException.class, () -> values.set(key("a"), null));
        assertThrows(IllegalArgumentException.class, () -> values.set(key("a"), "x", Duration.ZERO));
    }

    @Test
    void keysAndExpiration() {
        var values = template.opsForValue();
        values.set(key("a"), "1", Duration.ofSeconds(100));
        assertTrue(template.getExpire(key("a"), TimeUnit.MILLISECONDS) > 90_000);
        assertTrue(template.persist(key("a")));
        assertEquals(-1, template.getExpire(key("a"), TimeUnit.MILLISECONDS));
        assertEquals(-2, template.getExpire(key("none")));
        assertTrue(template.expire(key("a"), 5, TimeUnit.MINUTES));
        assertTrue(template.getExpire(key("a"), TimeUnit.MINUTES) >= 4);
        assertFalse(template.expire(key("none"), Duration.ofSeconds(1)));
        assertTrue(template.expireAt(key("a"), Instant.now().minusSeconds(5)));
        assertFalse(template.hasKey(key("a")));

        values.set(key("a"), "1");
        assertEquals("string", template.type(key("a")));
        assertEquals("none", template.type(key("none")));
        template.rename(key("a"), key("b"));
        assertCode("ERR", () -> template.rename(key("a"), key("b")));
        values.set(key("a"), "2");
        assertFalse(template.renameIfAbsent(key("a"), key("b")));
        assertTrue(template.unlink(key("a")));
        assertTrue(template.delete(key("b")));
        assertFalse(template.delete(key("b")));
    }

    @Test
    void severalKeysOfDifferentSlots() {
        var keys = scattered(50);
        var expected = new HashMap<String, String>();
        keys.subList(0, 40).forEach(key -> expected.put(key, "value of " + key));
        template.opsForValue().multiSet(expected);
        assertEquals(keys.stream().map(expected::get).toList(), template.opsForValue().multiGet(keys));
        assertEquals(40, template.countExistingKeys(keys));
        assertEquals(10, template.unlink(keys.subList(0, 10)));
        assertEquals(30, template.delete(keys));
        assertThrows(IllegalArgumentException.class, () -> template.delete(List.of()));
        assertTrue(template.opsForValue().multiSetIfAbsent(Map.of(key("a"), "1", key("b"), "2")));
        assertFalse(template.opsForValue().multiSetIfAbsent(Map.of(key("a"), "1", key("c"), "2")));
        assertNull(template.opsForValue().get(key("c")));
    }

    @Test
    void hashes() {
        var hashes = template.<String, String>opsForHash();
        hashes.put(key("h"), "a", "1");
        hashes.putAll(key("h"), Map.of("b", "2", "c", "3"));
        hashes.putAll(key("h"), Map.of());
        assertEquals("1", hashes.get(key("h"), "a"));
        assertNull(hashes.get(key("h"), "x"));
        assertEquals(Arrays.asList("2", null, "1"), hashes.multiGet(key("h"), List.of("b", "x", "a")));
        assertEquals(Map.of("a", "1", "b", "2", "c", "3"), hashes.entries(key("h")));
        assertEquals(Map.of(), hashes.entries(key("none")));
        assertEquals(Set.of("a", "b", "c"), hashes.keys(key("h")));
        assertEquals(Set.of("1", "2", "3"), new HashSet<>(hashes.values(key("h"))));
        assertFalse(hashes.putIfAbsent(key("h"), "a", "5"));
        assertEquals(3, hashes.size(key("h")));
        assertEquals(6, hashes.increment(key("h"), "a", 5));
        assertEquals(6.5, hashes.increment(key("h"), "a", 0.5));
        assertTrue(hashes.hasKey(key("h"), "b"));
        assertEquals(2, hashes.delete(key("h"), "a", "b", "x"));

        var large = new HashMap<String, String>();
        IntStream.range(0, 1000).forEach(i -> large.put("field" + i, "value" + i));
        hashes.putAll(key("large"), large);
        var found = new HashMap<String, String>();
        try (var cursor = hashes.scan(key("large"), ScanOptions.NONE)) {
            cursor.forEachRemaining(entry -> found.put(entry.getKey(), entry.getValue()));
        }
        assertEquals(large, found);
        template.opsForValue().set(key("s"), "x");
        assertCode("WRONGTYPE", () -> hashes.entries(key("s")));
    }

    @Test
    void lists() {
        var lists = template.opsForList();
        assertEquals(1, lists.rightPush(key("l"), "b"));
        assertEquals(2, lists.leftPush(key("l"), "a"));
        assertEquals(4, lists.rightPushAll(key("l"), List.of("c", "d")));
        assertEquals(List.of("a", "b", "c", "d"), lists.range(key("l"), 0, -1));
        assertEquals("d", lists.index(key("l"), -1));
        lists.set(key("l"), 0, "A");
        assertEquals("A", lists.leftPop(key("l")));
        assertEquals("d", lists.rightPop(key("l")));
        assertEquals("b", lists.move(key("l"), ListOperations.Direction.LEFT, key("m"), ListOperations.Direction.RIGHT));
        assertEquals(List.of("c"), lists.leftPop(key("l"), 5));
        assertNull(lists.leftPop(key("l"), 5));
        assertNull(lists.leftPop(key("l")));
        lists.leftPushAll(key("m"), List.of("x", "y", "x"));
        assertEquals(List.of("x", "y", "x", "b"), lists.range(key("m"), 0, -1));
        assertEquals(1, lists.remove(key("m"), -1, "x"));
        lists.trim(key("m"), 0, 1);
        assertEquals(List.of("x", "y"), lists.range(key("m"), 0, -1));
        assertEquals(2, lists.size(key("m")));
    }

    @Test
    void waitsForElementsLongerThanTheTimeout() throws Exception {
        var lists = template.opsForList();
        assertNull(lists.leftPop(key("q"), Duration.ofMillis(100)));
        Future<String> popped;
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            popped = executor.submit(() -> lists.rightPop(key("q"), Duration.ofSeconds(30)));
            Thread.sleep(300);
            lists.leftPush(key("q"), "x");
        }
        assertEquals("x", popped.get());
    }

    @Test
    void sets() {
        var sets = template.opsForSet();
        assertEquals(3, sets.add(key("s"), "a", "b", "c"));
        assertEquals(1, sets.add(key("t"), "b"));
        assertEquals(Set.of("a", "b", "c"), sets.members(key("s")));
        assertTrue(sets.isMember(key("s"), "a"));
        assertFalse(sets.isMember(key("s"), "x"));
        assertEquals(Set.of("b"), sets.intersect(List.of(key("s"), key("t"))));
        assertEquals(Set.of("a", "c"), sets.difference(List.of(key("s"), key("t"))));
        assertTrue(sets.move(key("s"), "c", key("t")));
        assertEquals(Set.of("a", "b", "c"), sets.union(List.of(key("s"), key("t"))));
        assertEquals(1, sets.remove(key("s"), "a", "x"));
        assertEquals("b", sets.randomMember(key("s")));
        assertEquals("b", sets.pop(key("s")));
        assertNull(sets.pop(key("s")));
        assertEquals(0, sets.size(key("s")));
        var many = IntStream.range(0, 1000).mapToObj(i -> "m" + i).toArray(String[]::new);
        sets.add(key("many"), many);
        assertEquals(100, sets.scan(key("many"), ScanOptions.scanOptions().match("m1??").count(50).build()).stream()
                .distinct().count());
    }

    @Test
    void sortedSets() {
        var sets = template.opsForZSet();
        assertTrue(sets.add(key("z"), "b", 2));
        assertFalse(sets.add(key("z"), "b", 2.5));
        assertEquals(2, sets.add(key("z"), Set.of(new TypedTuple<>("a", 1), new TypedTuple<>("c", Double.POSITIVE_INFINITY))));
        assertEquals(List.of("a", "b", "c"), List.copyOf(sets.range(key("z"), 0, -1)));
        assertEquals(List.of("c", "b"), List.copyOf(sets.reverseRange(key("z"), 0, 1)));
        assertEquals(List.of(new TypedTuple<>("a", 1), new TypedTuple<>("b", 2.5)),
                List.copyOf(sets.rangeWithScores(key("z"), 0, 1)));
        assertEquals(new TypedTuple<>("c", Double.POSITIVE_INFINITY),
                sets.reverseRangeWithScores(key("z"), 0, 0).iterator().next());
        assertEquals(List.of("a", "b"), List.copyOf(sets.rangeByScore(key("z"), 1, 2.5)));
        assertEquals(Set.of("b"), sets.rangeByScore(key("z"), Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY, 1, 1));
        assertEquals(List.of("b", "a"), List.copyOf(sets.reverseRangeByScore(key("z"), 1, 2.5)));
        assertEquals(Set.of(new TypedTuple<>("a", 1)), sets.rangeByScoreWithScores(key("z"), 0, 2));
        assertEquals(3.5, sets.incrementScore(key("z"), "b", 1));
        assertEquals(3.5, sets.score(key("z"), "b"));
        assertNull(sets.score(key("z"), "x"));
        assertEquals(1, sets.rank(key("z"), "b"));
        assertEquals(2, sets.reverseRank(key("z"), "a"));
        assertNull(sets.rank(key("z"), "x"));
        assertEquals(2, sets.count(key("z"), 1, 4));
        assertEquals(Set.of(new TypedTuple<>("a", 1)), sets.popMin(key("z"), 1));
        assertEquals(1, sets.popMax(key("z"), 1).size());
        assertEquals(1, sets.removeRangeByScore(key("z"), 0, 10));
        sets.add(key("z"), "a", 1);
        sets.add(key("z"), "b", 1);
        assertEquals(1, sets.removeRange(key("z"), 0, 0));
        assertEquals(1, sets.remove(key("z"), "b"));
        assertEquals(0, sets.size(key("z")));
    }

    @Test
    void scansAllKeys() {
        var keys = scattered(500);
        template.executePipelined(operations -> {
            keys.forEach(key -> operations.opsForValue().set(key, "x"));
            return null;
        });
        String pattern = keys.getFirst().substring(0, keys.getFirst().length() - 1) + "*";
        assertEquals(new HashSet<>(keys), template.keys(pattern));
        try (var cursor = template.scan(ScanOptions.scanOptions().match(pattern).count(100).build())) {
            var found = new HashSet<String>();
            cursor.forEachRemaining(found::add);
            assertEquals(new HashSet<>(keys), found);
        }
        assertEquals(500, template.delete(keys));
        assertEquals(Set.of(), template.keys(pattern));
    }

    @Test
    void pipelines() {
        var keys = scattered(2500);
        List<Object> results = template.executePipelined(operations -> {
            for (String key : keys) {
                assertNull(operations.opsForValue().increment(key, keys.indexOf(key)));
            }
            operations.opsForValue().get(key("none"));
            operations.opsForHash().entries(key("none"));
            return null;
        });
        var expected = new ArrayList<Object>(IntStream.range(0, 2500).mapToObj(i -> (Object) (long) i).toList());
        expected.add(null);
        expected.add(Map.of());
        assertEquals(expected, results);
        template.delete(keys);

        assertEquals(List.of(), template.executePipelined(_ -> null));
        assertCode("WRONGTYPE", () -> template.executePipelined(operations -> {
            operations.opsForValue().set(key("a"), "x");
            operations.opsForList().leftPop(key("a"));
            operations.opsForValue().set(key("b"), "y");
            return null;
        }));
        assertEquals("y", template.opsForValue().get(key("b")));
        assertThrows(IllegalStateException.class, () -> template.executePipelined(operations -> operations.scan(ScanOptions.NONE)));
        assertThrows(IllegalStateException.class, () -> template.executePipelined(operations ->
                operations.opsForList().leftPop(key("a"), Duration.ofSeconds(1))));
    }

    @Test
    void transactions() {
        List<Object> results = template.execute(operations -> {
            operations.multi();
            assertNull(operations.opsForValue().increment(key("n")));
            operations.opsForValue().get(key("none"));
            operations.opsForSet().add(key("s"), "a");
            operations.opsForSet().members(key("s"));
            return operations.exec();
        });
        assertEquals(Arrays.asList(1L, null, 1L, Set.of("a")), results);

        template.execute(operations -> {
            operations.multi();
            operations.opsForValue().increment(key("n"));
            operations.discard();
            assertEquals("1", operations.opsForValue().get(key("n")));
            operations.multi();
            assertEquals(List.of(), operations.exec());
            return null;
        });

        // Commands that the server refuses to queue prevent the whole transaction
        assertCode("ERR", () -> template.execute(operations -> {
            operations.multi();
            operations.opsForValue().increment(key("n"));
            operations.execute("GET", List.of(key("a"), key("b"), key("c")));
            return operations.exec();
        }));
        assertEquals("1", template.opsForValue().get(key("n")));
        assertThrows(IllegalStateException.class, () -> template.multi());
        assertThrows(IllegalStateException.class, () -> template.execute(RedisTemplate::exec));
    }

    @Test
    void watchedKeys() {
        template.opsForValue().set(key("n"), "1");
        SessionCallback<String, String, List<Object>> undisturbed = operations -> {
            operations.watch(key("n"));
            operations.watch(List.of(key("m")));
            long n = Long.parseLong(operations.opsForValue().get(key("n")));
            operations.multi();
            operations.opsForValue().set(key("n"), String.valueOf(n + 1));
            return operations.exec();
        };
        assertEquals(1, template.execute(undisturbed).size());
        assertEquals("2", template.opsForValue().get(key("n")));

        List<Object> disturbed = template.execute(operations -> {
            operations.watch(key("n"));
            template.opsForValue().set(key("n"), "50");
            operations.multi();
            operations.opsForValue().set(key("n"), "3");
            return operations.exec();
        });
        assertEquals(List.of(), disturbed);
        assertEquals("50", template.opsForValue().get(key("n")));

        assertThrows(ArithmeticException.class, () -> template.execute(operations -> {
            operations.watch(key("n"));
            throw new ArithmeticException();
        }));
        List<Object> unwatched = template.execute(operations -> {
            operations.watch(key("n"));
            template.opsForValue().set(key("n"), "60");
            operations.unwatch();
            operations.multi();
            operations.opsForValue().increment(key("n"));
            return operations.exec();
        });
        assertEquals(List.of(61L), unwatched);
    }

    @Test
    void watchedKeysPreventLostUpdates() throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = new ArrayList<Future<?>>();
            for (int thread = 0; thread < 8; thread++) {
                results.add(executor.submit(() -> {
                    for (int i = 0; i < 25; i++) {
                        while (template.execute(operations -> {
                            operations.watch(key("n"));
                            String current = operations.opsForValue().get(key("n"));
                            operations.multi();
                            operations.opsForValue().set(key("n"),
                                    String.valueOf(current == null ? 1 : Long.parseLong(current) + 1));
                            return operations.exec();
                        }).isEmpty()) {
                            Thread.yield();
                        }
                    }
                }));
            }
            for (var result : results) {
                result.get();
            }
        }
        assertEquals("200", template.opsForValue().get(key("n")));
    }

    @Test
    void scripts() {
        var script = RedisScript.of("return redis.call('INCRBY', KEYS[1], ARGV[1]) -- " + prefix, Long.class);
        assertEquals(5, template.execute(script, List.of(key("n")), 5));
        assertEquals(7, template.execute(script, List.of(key("n")), "2"));
        assertEquals(List.of(1L, "a", List.of()),
                template.execute(RedisScript.of("return {1, 'a', {}}", List.class), List.of()));
        assertEquals("x", template.execute(RedisScript.of("return ARGV[1]", String.class), List.of(), "x"));
        assertNull(template.execute(RedisScript.of("return nil", String.class), List.of()));
        assertFalse(template.execute(RedisScript.of("return false", Boolean.class), List.of()));
        assertTrue(template.execute(RedisScript.of("return 1", Boolean.class), List.of()));
        assertThrows(RedisCommandException.class, () -> template.execute(RedisScript.of("syntax error", Long.class), List.of()));
        assertEquals(List.of(8L), template.executePipelined(operations -> operations.execute(script, List.of(key("n")), 1)));
    }

    @Test
    void otherCommands() {
        template.opsForValue().set(key("bits"), "a");
        assertEquals(3L, template.execute("BITCOUNT", List.of(key("bits"))));
        assertEquals(List.of("1", "2"), template.execute("RPUSH", List.of(key("l")), 1, "2") instanceof Long
                ? template.execute("LRANGE", List.of(key("l")), 0, -1) : null);
        assertCode("ERR", () -> template.execute("NOSUCHCOMMAND", List.of()));
        for (String forbidden : List.of("subscribe", "MULTI", "Select", "client")) {
            assertThrows(IllegalArgumentException.class, () -> template.execute(forbidden, List.of()));
        }
    }

    @Test
    void jsonAndBinaryValues() {
        record User(String name, List<Integer> scores) {}
        var users = new RedisTemplate<>(factory, RedisSerializer.string(), RedisSerializer.json(User.class));
        var user = new User("Ann", List.of(1, 2));
        users.opsForValue().set(key("u"), user);
        users.<String, User>opsForHash().put(key("h"), "f", user);
        assertEquals(user, users.opsForValue().get(key("u")));
        assertEquals(user, users.<String, User>opsForHash().get(key("h"), "f"));
        assertEquals("{\"name\":\"Ann\",\"scores\":[1,2]}", template.opsForValue().get(key("u")));

        var binary = new RedisTemplate<>(factory, RedisSerializer.string(), RedisSerializer.byteArray());
        var bytes = new byte[5_000_000];
        new Random(1).nextBytes(bytes);
        binary.opsForValue().set(key("b"), bytes);
        assertArrayEquals(bytes, binary.opsForValue().get(key("b")));
    }

    @Test
    void manyThreadsShareFewConnections() throws Exception {
        var keys = scattered(20);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = new ArrayList<Future<?>>();
            for (int thread = 0; thread < 200; thread++) {
                int id = thread;
                results.add(executor.submit(() -> {
                    for (int i = 0; i < 20; i++) {
                        template.opsForValue().increment(keys.get(i));
                        String own = keys.get(i) + ":" + id;
                        template.opsForValue().set(own, own, Duration.ofSeconds(20));
                        assertEquals(own, template.opsForValue().get(own));
                    }
                }));
            }
            for (var result : results) {
                result.get();
            }
        }
        assertEquals(java.util.Collections.nCopies(20, "200"), template.opsForValue().multiGet(keys));
        template.delete(keys);
    }

    protected static String next(BlockingQueue<String> queue) throws InterruptedException {
        String message = queue.poll(10, TimeUnit.SECONDS);
        assertNotNull(message, "No message has arrived");
        return message;
    }

    @Test
    void publishAndSubscribe() throws Exception {
        var received = new LinkedBlockingQueue<String>();
        String channel = key("news.sport");
        try (var container = new RedisMessageListenerContainer(factory)) {
            MessageListener listener = message -> received.add(message.getChannel() + "=" + message);
            container.addMessageListener(message -> {
                throw new IllegalStateException("Must not disturb the other listeners");
            }, ChannelTopic.of(channel));
            container.addMessageListener(listener, ChannelTopic.of(channel));
            for (int i = 0; i < 100; i++) {
                template.convertAndSend(channel, "größe" + i);
            }
            for (int i = 0; i < 100; i++) {
                assertEquals(channel + "=größe" + i, next(received));
            }
            container.removeMessageListener(listener);
            // The server compares patterns with the whole name of the channel, braces included
            container.addMessageListener(listener, List.of(PatternTopic.of(prefix + "new*"), ChannelTopic.of(key("other"))));
            template.convertAndSend(channel, "x");
            assertEquals(channel + "=x", next(received));
            template.convertAndSend(key("other"), "y");
            assertEquals(key("other") + "=y", next(received));
            assertTrue(received.isEmpty());
        }
    }

    @Test
    void subscribesAgainAfterLosingTheConnection() throws Exception {
        var received = new LinkedBlockingQueue<String>();
        try (var container = new RedisMessageListenerContainer(factory)) {
            container.addMessageListener(message -> received.add(message.toString()), ChannelTopic.of(key("c")));
            for (RedisNode node : factory.executor().masters()) {
                factory.executor().execute(node, Command.of("CLIENT", "KILL", "TYPE", "pubsub"));
            }
            long end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
            while (received.isEmpty() && System.nanoTime() < end) {
                template.convertAndSend(key("c"), "again");
                Thread.sleep(100);
            }
            assertEquals("again", next(received));
        }
    }

    @Test
    void keepsTheOrderOfSortedResults() {
        var sets = template.opsForZSet();
        var expected = new LinkedHashSet<String>();
        for (int i = 0; i < 300; i++) {
            sets.add(key("z"), "m" + i, i);
            expected.add("m" + i);
        }
        assertEquals(List.copyOf(expected), List.copyOf(sets.range(key("z"), 0, -1)));
    }

    protected static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
