package dev.todaka.summarloom.redis;

/** The messages of one channel. */
public record ChannelTopic(String getTopic) implements Topic {
    public static ChannelTopic of(String topic) {
        return new ChannelTopic(topic);
    }
}
