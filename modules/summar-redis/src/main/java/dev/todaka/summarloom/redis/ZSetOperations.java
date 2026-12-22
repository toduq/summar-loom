package dev.todaka.summarloom.redis;

import java.util.Arrays;
import java.util.Set;

/** Operations on sorted sets, whose members are ordered by a score. */
public final class ZSetOperations<K, V> {

    private final RedisTemplate<K, V> template;

    ZSetOperations(RedisTemplate<K, V> template) {
        this.template = template;
    }

    private Command command(String name, K key) {
        return Command.of(name).key(template.key(key));
    }

    /** Returns whether the member is new. Otherwise, only its score changes. */
    public Boolean add(K key, V value, double score) {
        return template.run(command("ZADD", key).arg(score).arg(template.value(value)), Replies::toBoolean);
    }

    /** Returns how many members are new. */
    public Long add(K key, Set<TypedTuple<V>> tuples) {
        var command = command("ZADD", key);
        tuples.forEach(tuple -> command.arg(tuple.score()).arg(template.value(tuple.value())));
        return template.run(command, Replies::toLong);
    }

    @SafeVarargs
    @SuppressWarnings("varargs") // The array is only read
    public final Long remove(K key, V... values) {
        return template.run(command("ZREM", key).args(template.values(Arrays.asList(values))), Replies::toLong);
    }

    /** Returns the new score. */
    public Double incrementScore(K key, V value, double delta) {
        return template.run(command("ZINCRBY", key).arg(delta).arg(template.value(value)), Replies::toDouble);
    }

    /** Returns null if the member does not exist. */
    public Double score(K key, V value) {
        return template.run(command("ZSCORE", key).arg(template.value(value)), Replies::toDouble);
    }

    /** Returns the position starting with 0, or null if the member does not exist. */
    public Long rank(K key, V value) {
        return template.run(command("ZRANK", key).arg(template.value(value)), Replies::toLong);
    }

    public Long reverseRank(K key, V value) {
        return template.run(command("ZREVRANK", key).arg(template.value(value)), Replies::toLong);
    }

    /** Returns the members from the first to the last position, including both. Negative ones count from the end. */
    public Set<V> range(K key, long start, long end) {
        return template.run(command("ZRANGE", key).arg(start).arg(end), template::toSet);
    }

    public Set<V> reverseRange(K key, long start, long end) {
        return template.run(command("ZRANGE", key).arg(start).arg(end).arg("REV"), template::toSet);
    }

    public Set<TypedTuple<V>> rangeWithScores(K key, long start, long end) {
        return template.run(command("ZRANGE", key).arg(start).arg(end).arg("WITHSCORES"), template::toTuples);
    }

    public Set<TypedTuple<V>> reverseRangeWithScores(K key, long start, long end) {
        return template.run(command("ZRANGE", key).arg(start).arg(end).arg("REV").arg("WITHSCORES"), template::toTuples);
    }

    /** Returns the members with a score from min to max, including both. */
    public Set<V> rangeByScore(K key, double min, double max) {
        return template.run(command("ZRANGE", key).arg(min).arg(max).arg("BYSCORE"), template::toSet);
    }

    public Set<V> rangeByScore(K key, double min, double max, long offset, long count) {
        return template.run(command("ZRANGE", key).arg(min).arg(max).arg("BYSCORE").arg("LIMIT").arg(offset).arg(count),
                template::toSet);
    }

    public Set<V> reverseRangeByScore(K key, double min, double max) {
        return template.run(command("ZRANGE", key).arg(max).arg(min).arg("BYSCORE").arg("REV"), template::toSet);
    }

    public Set<TypedTuple<V>> rangeByScoreWithScores(K key, double min, double max) {
        return template.run(command("ZRANGE", key).arg(min).arg(max).arg("BYSCORE").arg("WITHSCORES"), template::toTuples);
    }

    /** Returns how many members have a score from min to max. */
    public Long count(K key, double min, double max) {
        return template.run(command("ZCOUNT", key).arg(min).arg(max), Replies::toLong);
    }

    public Long size(K key) {
        return template.run(command("ZCARD", key), Replies::toLong);
    }

    public Long removeRange(K key, long start, long end) {
        return template.run(command("ZREMRANGEBYRANK", key).arg(start).arg(end), Replies::toLong);
    }

    public Long removeRangeByScore(K key, double min, double max) {
        return template.run(command("ZREMRANGEBYSCORE", key).arg(min).arg(max), Replies::toLong);
    }

    /** Removes and returns the members with the lowest scores. */
    public Set<TypedTuple<V>> popMin(K key, long count) {
        return template.run(command("ZPOPMIN", key).arg(count), template::toTuples);
    }

    public Set<TypedTuple<V>> popMax(K key, long count) {
        return template.run(command("ZPOPMAX", key).arg(count), template::toTuples);
    }
}
