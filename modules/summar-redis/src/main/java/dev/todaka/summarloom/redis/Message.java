package dev.todaka.summarloom.redis;

import java.nio.charset.StandardCharsets;

/** A message that was published on a channel. */
public record Message(String getChannel, byte[] getBody) {

    /** Returns the body as text. */
    @Override
    public String toString() {
        return new String(getBody, StandardCharsets.UTF_8);
    }
}
