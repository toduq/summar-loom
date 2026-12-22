package dev.todaka.summarloom.redis;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** A command with its arguments, some of which are keys. */
final class Command {

    private final List<byte[]> arguments = new ArrayList<>();
    private final List<byte[]> keys = new ArrayList<>();
    private byte[] route;
    private Duration blocking = Duration.ZERO;

    /** @param words the name, possibly followed by arguments */
    static Command of(String... words) {
        var command = new Command();
        for (String word : words) {
            command.arg(word);
        }
        return command;
    }

    Command key(byte[] key) {
        keys.add(key);
        return arg(key);
    }

    /** Selects a node of a cluster for a command without keys, so that it is always the same one. */
    Command route(byte[] route) {
        this.route = route;
        return this;
    }

    Command keys(List<byte[]> keys) {
        keys.forEach(this::key);
        return this;
    }

    Command arg(byte[] argument) {
        arguments.add(argument);
        return this;
    }

    Command arg(String argument) {
        return arg(argument.getBytes(StandardCharsets.UTF_8));
    }

    Command arg(long argument) {
        return arg(Long.toString(argument));
    }

    Command arg(double argument) {
        return arg(argument == Double.POSITIVE_INFINITY ? "+inf"
                : argument == Double.NEGATIVE_INFINITY ? "-inf" : Double.toString(argument));
    }

    Command args(List<byte[]> arguments) {
        this.arguments.addAll(arguments);
        return this;
    }

    /** Declares that the server can take this long before it replies. */
    Command blocking(Duration duration) {
        blocking = duration;
        return this;
    }

    List<byte[]> keys() {
        return keys;
    }

    /** Returns null if any node can run the command. */
    byte[] route() {
        return route;
    }

    Duration blocking() {
        return blocking;
    }

    void writeTo(ByteArrayOutputStream out) {
        writeLength(out, '*', arguments.size());
        for (byte[] argument : arguments) {
            writeLength(out, '$', argument.length);
            out.writeBytes(argument);
            out.write('\r');
            out.write('\n');
        }
    }

    private static void writeLength(ByteArrayOutputStream out, char type, int length) {
        out.writeBytes((type + Integer.toString(length) + "\r\n").getBytes(StandardCharsets.US_ASCII));
    }

    /** Without the arguments, which can be confidential. */
    @Override
    public String toString() {
        return new String(arguments.getFirst(), StandardCharsets.UTF_8);
    }
}
