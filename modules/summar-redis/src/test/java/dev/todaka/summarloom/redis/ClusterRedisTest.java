package dev.todaka.summarloom.redis;

import static org.junit.jupiter.api.Assertions.*;

import dev.todaka.summarloom.context.SummarApplication;
import dev.todaka.summarloom.redis.RedisProperties.Cluster;
import dev.todaka.summarloom.redis.RedisProperties.Ssl;
import dev.todaka.summarloom.redis.RedisProperties.VerifyMode;
import dev.todaka.summarloom.redis.sample.ShopApplication;
import dev.todaka.summarloom.redis.sample.StockService;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

@EnabledIfEnvironmentVariable(named = "SUMMAR_REDIS_TEST_CLUSTER_PORT", matches = ".+")
class ClusterRedisTest extends RedisOperationsTest {

    private static final int THREADS = 8;

    private static int port(int node) {
        return Integer.parseInt(System.getenv("SUMMAR_REDIS_TEST_CLUSTER_PORT")) + node;
    }

    private static List<String> nodes() {
        // The first one does not exist
        return List.of("127.0.0.1:1", "127.0.0.1:" + port(0), "127.0.0.1:" + port(4));
    }

    @Override
    RedisProperties properties() {
        return RedisProperties.ofCluster(nodes(), null, "secret");
    }

    private Object run(RedisNode node, String... command) {
        return Replies.convert(factory.executor().execute(node, Command.of(command)), Replies::toObject);
    }

    private static int slot(String key) {
        return Slots.of(bytes(key));
    }

    /** Returns the master that owns the slot of the current keys, and another one. */
    private List<RedisNode> ownerAndOther() {
        var executor = factory.executor();
        var owner = executor.masters().stream().filter(node -> {
            Object reply = executor.execute(node, Command.of("EXISTS").key(bytes(key(""))));
            return !(reply instanceof RedisError);
        }).findFirst().orElseThrow();
        return List.of(owner, executor.masters().stream().filter(node -> !node.equals(owner)).findFirst().orElseThrow());
    }

    private void startMove(int slot, RedisNode from, RedisNode to) {
        run(to, "CLUSTER", "SETSLOT", "" + slot, "IMPORTING", (String) run(from, "CLUSTER", "MYID"));
        run(from, "CLUSTER", "SETSLOT", "" + slot, "MIGRATING", (String) run(to, "CLUSTER", "MYID"));
    }

    private void moveKeys(int slot, RedisNode from, RedisNode to) {
        while (run(from, "CLUSTER", "GETKEYSINSLOT", "" + slot, "3") instanceof List<?> keys && !keys.isEmpty()) {
            // The nodes communicate by TLS
            var command = Command.of("MIGRATE", to.host(), "" + (to.port() + 1000), "", "0", "5000", "AUTH", "secret", "KEYS");
            keys.forEach(key -> command.arg((String) key));
            Replies.convert(factory.executor().execute(from, command), Replies::toObject);
        }
    }

    private void finishMove(int slot, RedisNode from, RedisNode to) {
        String id = (String) run(to, "CLUSTER", "MYID");
        for (RedisNode node : List.of(to, from)) {
            run(node, "CLUSTER", "SETSLOT", "" + slot, "NODE", id);
        }
    }

    @Test
    void refusesToCombineDifferentSlots() {
        assertThrows(IllegalArgumentException.class, () -> template.rename("a", "b"));
        assertThrows(IllegalArgumentException.class, () -> template.opsForSet().union(List.of("a", "b")));
        assertThrows(IllegalArgumentException.class, () -> template.executePipelined(operations -> {
            operations.opsForValue().set(key("a"), "1");
            return operations.delete(List.of("a", "b"));
        }));
        assertFalse(template.hasKey(key("a")), "Nothing must have been run");
        assertThrows(IllegalArgumentException.class, () -> template.execute(operations -> {
            operations.multi();
            operations.opsForValue().set("a", "1");
            operations.opsForValue().set("b", "1");
            return operations.exec();
        }));
        assertThrows(IllegalArgumentException.class, () -> template.execute(operations -> {
            operations.watch("a");
            operations.multi();
            operations.opsForValue().set("b", "1");
            return operations.exec();
        }));
    }

    @Test
    void usesTlsWithAllNodes() {
        var properties = new RedisProperties(null, null, 0, null, "secret", 0, null, Duration.ofSeconds(10),
                Duration.ofSeconds(5), new Ssl(true, System.getenv("SUMMAR_REDIS_TEST_CA"), VerifyMode.FULL), null,
                new Cluster(List.of("127.0.0.1:" + port(1000)), 5));
        try (var encrypted = new RedisConnectionFactory(properties)) {
            var values = new StringRedisTemplate(encrypted).opsForValue();
            var expected = new HashMap<String, String>();
            scattered(30).forEach(key -> expected.put(key, key));
            values.multiSet(expected);
            assertEquals(scattered(30), values.multiGet(scattered(30)));
            assertTrue(encrypted.executor().masters().stream().allMatch(node -> node.port() >= port(1000)));
        }
    }

    @Test
    void followsASlotThatIsBeingMoved() {
        var values = template.opsForValue();
        values.multiSet(Map.of(key("a"), "1", key("b"), "2"));
        var nodes = ownerAndOther();
        int slot = slot(key("a"));
        startMove(slot, nodes.get(0), nodes.get(1));
        // Both keys are still there, but new ones are created on the other node
        assertEquals("1", values.get(key("a")));
        values.set(key("new"), "3");
        assertEquals("3", values.get(key("new")));
        moveKeys(slot, nodes.get(0), nodes.get(1));
        assertEquals("1", values.get(key("a")));
        assertEquals(List.of("1", "2", "3"), values.multiGet(List.of(key("a"), key("b"), key("new"))));
        assertEquals(List.of(2L, 3L), template.executePipelined(operations -> {
            operations.opsForValue().increment(key("a"));
            operations.opsForValue().increment(key("b"));
            return null;
        }));
        // A transaction must wait for the end
        assertCode("TRYAGAIN", () -> template.execute(operations -> {
            operations.multi();
            operations.opsForValue().increment(key("a"));
            return operations.exec();
        }));
        assertEquals("2", values.get(key("a")));
        finishMove(slot, nodes.get(0), nodes.get(1));
        assertEquals(List.of(3L), template.execute(operations -> {
            operations.multi();
            operations.opsForValue().increment(key("a"));
            return operations.exec();
        }));
        assertEquals(nodes.get(1), ownerAndOther().getFirst());
    }

    @Test
    void doesNotCommitIfAWatchedSlotHasMoved() {
        var values = template.opsForValue();
        values.set(key("a"), "1");
        var nodes = ownerAndOther();
        int slot = slot(key("a"));
        List<Object> results = template.execute(operations -> {
            operations.watch(key("a"));
            startMove(slot, nodes.get(0), nodes.get(1));
            moveKeys(slot, nodes.get(0), nodes.get(1));
            finishMove(slot, nodes.get(0), nodes.get(1));
            operations.multi();
            operations.opsForValue().set(key("a"), "2");
            return operations.exec();
        });
        assertEquals(List.of(), results);
        assertEquals("1", values.get(key("a")));
    }

    /** Runs a task in several threads while another one changes the cluster. Returns how often it has succeeded. */
    private long runWhile(Callable<?> task, Runnable change) throws Exception {
        var count = new AtomicLong();
        var stopped = new AtomicBoolean();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = new ArrayList<Future<?>>();
            for (int i = 0; i < THREADS; i++) {
                results.add(executor.submit(() -> {
                    while (!stopped.get()) {
                        task.call();
                        count.incrementAndGet();
                    }
                    return null;
                }));
            }
            try {
                change.run();
            } finally {
                stopped.set(true);
            }
            for (var result : results) {
                result.get();
            }
        }
        return count.get();
    }

    @Test
    void neitherLosesNorRepeatsCommandsWhileSlotsMove() throws Exception {
        var keys = IntStream.range(0, 20).mapToObj(i -> key("n" + i)).toList();
        int slot = slot(keys.getFirst());
        var next = new AtomicLong();
        template.opsForValue().set(keys.getFirst(), "0");
        long count = runWhile(() -> {
            int i = (int) (next.getAndIncrement() % 18);
            return switch (i % 3) {
                case 0 -> template.opsForValue().increment(keys.get(i));
                case 1 -> template.executePipelined(operations -> operations.opsForValue().increment(keys.get(i)));
                default -> template.execute(operations -> {
                    operations.multi();
                    operations.opsForValue().increment(keys.get(i));
                    return operations.exec();
                });
            };
        }, () -> {
            for (int round = 0; round < 15; round++) {
                var nodes = ownerAndOther();
                startMove(slot, nodes.get(0), nodes.get(1));
                sleep(10);
                moveKeys(slot, nodes.get(0), nodes.get(1));
                sleep(10);
                finishMove(slot, nodes.get(0), nodes.get(1));
                sleep(50);
            }
        });
        long sum = template.opsForValue().multiGet(keys).stream().filter(java.util.Objects::nonNull)
                .mapToLong(Long::parseLong).sum();
        assertEquals(count, sum);
        assertTrue(count > 200, "Only " + count + " commands");
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Returns a replica of the master. */
    private RedisNode replicaOf(RedisNode master) {
        String id = (String) run(master, "CLUSTER", "MYID");
        for (String line : ((String) run(master, "CLUSTER", "NODES")).split("\n")) {
            String[] words = line.split(" ");
            if (words[3].equals(id) && words[2].equals("slave") && words[7].equals("connected")) {
                return IntStream.range(0, 6).mapToObj(i -> new RedisNode("127.0.0.1", port(i))).filter(node ->
                        run(node, "CLUSTER", "MYID").equals(words[0])).findFirst().orElseThrow();
            }
        }
        return null;
    }

    private RedisNode waitForReplicaOf(RedisNode master) {
        for (int i = 0; i < 200; i++) {
            var replica = replicaOf(master);
            if (replica != null && ((String) run(replica, "INFO", "replication")).contains("master_link_status:up")) {
                return replica;
            }
            sleep(100);
        }
        throw new AssertionError("The master has no replica");
    }

    @Test
    void followsAReplicaThatBecomesMaster() throws Exception {
        template.opsForValue().set(key("n"), "0");
        var master = ownerAndOther().getFirst();
        var replica = waitForReplicaOf(master);
        long count = runWhile(() -> template.opsForValue().increment(key("n")), () -> {
            run(replica, "CLUSTER", "FAILOVER");
            for (int i = 0; i < 100 && !((String) run(replica, "INFO", "replication")).contains("role:master"); i++) {
                sleep(50);
            }
            sleep(200);
        });
        assertEquals(count, Long.parseLong(template.opsForValue().get(key("n"))));
        assertEquals(replica, ownerAndOther().getFirst());
    }

    @Test
    void worksAgainAfterAMasterHasFailed() {
        var keys = scattered(30);
        var expected = new HashMap<String, String>();
        keys.forEach(key -> expected.put(key, key));
        template.opsForValue().multiSet(expected);
        template.opsForValue().set(key("a"), "x");
        var master = ownerAndOther().getFirst();
        waitForReplicaOf(master);
        assertEquals(1L, run(master, "WAIT", "1", "5000"));
        // servers.sh starts it again after some seconds, when the replica has taken over
        assertThrows(RedisConnectionFailureException.class, () -> run(master, "SHUTDOWN", "NOSAVE", "NOW"));
        long end = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        String value = null;
        while (value == null) {
            try {
                value = template.opsForValue().get(key("a"));
            } catch (RedisException e) {
                assertTrue(System.nanoTime() < end, "Not available again: " + e);
            }
        }
        assertEquals("x", value);
        // Other tests need all nodes
        waitForReplicaOf(ownerAndOther().getFirst());
        assertNotEquals(master, ownerAndOther().getFirst());
        template.opsForValue().set(key("a"), "y");
        assertEquals("y", template.opsForValue().get(key("a")));
    }

    @Test
    void worksInAnApplication() {
        try (var context = SummarApplication.run(ShopApplication.class,
                "--summar.data.redis.cluster.nodes=" + String.join(",", nodes()), "--summar.data.redis.password=secret")) {
            var service = context.getBean(StockService.class);
            service.add(key("apple"), 1);
            assertTrue(service.take(key("apple")));
            assertFalse(service.take(key("apple")));
        }
    }
}
