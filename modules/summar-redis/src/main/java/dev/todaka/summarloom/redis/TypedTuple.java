package dev.todaka.summarloom.redis;

/** A member of a sorted set with its score. */
public record TypedTuple<V>(V value, double score) {}
