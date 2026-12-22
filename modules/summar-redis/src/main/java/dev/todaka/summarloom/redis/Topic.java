package dev.todaka.summarloom.redis;

/** Which messages a listener receives. */
public sealed interface Topic permits ChannelTopic, PatternTopic {
    String getTopic();
}
