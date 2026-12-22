package dev.todaka.summarloom.redis;

/** The messages of all channels that match a pattern such as {@code news.*}. */
public record PatternTopic(String getTopic) implements Topic {
    public static PatternTopic of(String topic) {
        return new PatternTopic(topic);
    }
}
