package dev.todaka.summarloom.redis;

import dev.todaka.summarloom.core.ByteReader;
import java.io.EOFException;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Parses replies of the protocol RESP3 without trusting the lengths in them.
 *
 * <p>Replies are represented by null, byte[], String (only for simple strings such as OK), Long,
 * Double, Boolean, BigInteger, List, {@link MapReply}, {@link RedisError}, and {@link Push}.
 */
final class RespReader {

    /** A map, whose keys and values alternate in the list. */
    record MapReply(List<Object> entries) {}

    /** A message that is not a reply to a command. */
    record Push(List<Object> elements) {}

    static final class MalformedReplyException extends IOException {
        MalformedReplyException(String message) {
            super(message);
        }
    }

    private static final int MAX_LINE = 64 * 1024;
    private static final int MAX_DEPTH = 32;
    private static final int INITIAL_BUFFER = 8 * 1024;
    /** The limit of the server for a string, by default. */
    private static final int MAX_STRING = 512 * 1024 * 1024;

    private final ByteReader reader;

    RespReader(ByteReader reader) {
        this.reader = reader;
    }

    Object read() throws IOException {
        return read(0);
    }

    private Object read(int depth) throws IOException {
        if (depth > MAX_DEPTH) {
            throw new MalformedReplyException("The reply is nested too deeply");
        }
        String line = reader.readLine(MAX_LINE);
        if (line == null) {
            throw new EOFException("The server has closed the connection");
        }
        if (line.isEmpty()) {
            throw new MalformedReplyException("Empty line in a reply");
        }
        String rest = line.substring(1);
        return switch (line.charAt(0)) {
            case '+' -> utf8(rest);
            case '-' -> new RedisError(utf8(rest));
            case ':' -> number(rest);
            case '$' -> rest.equals("-1") ? null : string(rest);
            case '*' -> rest.equals("-1") ? null : elements(rest, 1, depth);
            case '_' -> null;
            case '#' -> switch (rest) {
                case "t" -> true;
                case "f" -> false;
                default -> throw new MalformedReplyException("Invalid boolean");
            };
            case ',' -> decimal(rest);
            case '(' -> bigNumber(rest);
            case '!' -> new RedisError(new String(string(rest), StandardCharsets.UTF_8));
            case '=' -> verbatim(string(rest));
            case '~' -> elements(rest, 1, depth);
            case '%' -> new MapReply(elements(rest, 2, depth));
            case '>' -> {
                if (depth > 0) {
                    throw new MalformedReplyException("Message within a reply");
                }
                yield new Push(elements(rest, 1, depth));
            }
            case '|' -> {
                // Attributes, which are followed by the reply itself
                elements(rest, 2, depth);
                yield read(depth + 1);
            }
            default -> throw new MalformedReplyException("Unknown type of a reply. Is this a Redis server?");
        };
    }

    /** Lines are read as ISO-8859-1, which keeps the bytes. */
    private static String utf8(String line) {
        return new String(line.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
    }

    private static long number(String text) throws MalformedReplyException {
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException _) {
            throw new MalformedReplyException("Invalid number in a reply");
        }
    }

    private static BigInteger bigNumber(String text) throws MalformedReplyException {
        try {
            // The conversion of very long numbers would take too much time
            if (text.length() <= 1000) {
                return new BigInteger(text);
            }
        } catch (NumberFormatException _) {
            // Handled below
        }
        throw new MalformedReplyException("Invalid number in a reply");
    }

    static double decimal(String text) throws MalformedReplyException {
        try {
            return switch (text) {
                case "inf", "+inf" -> Double.POSITIVE_INFINITY;
                case "-inf" -> Double.NEGATIVE_INFINITY;
                case "nan", "-nan" -> Double.NaN;
                default -> Double.parseDouble(text);
            };
        } catch (NumberFormatException _) {
            throw new MalformedReplyException("Invalid number in a reply");
        }
    }

    /** Removes the format, such as "txt:". */
    private static byte[] verbatim(byte[] value) throws MalformedReplyException {
        if (value.length < 4) {
            throw new MalformedReplyException("Invalid string in a reply");
        }
        return Arrays.copyOfRange(value, 4, value.length);
    }

    private static int length(String text, int maximum) throws MalformedReplyException {
        long length = number(text);
        if (length < 0 || length > maximum) {
            throw new MalformedReplyException("Invalid length in a reply");
        }
        return (int) length;
    }

    private byte[] string(String header) throws IOException {
        int length = length(header, MAX_STRING);
        // Grows with the data that has really arrived, and not on the word of the server
        var buffer = new byte[Math.min(length, INITIAL_BUFFER)];
        int position = 0;
        while (position < length) {
            if (position == buffer.length) {
                buffer = Arrays.copyOf(buffer, (int) Math.min(length, buffer.length * 2L));
            }
            int read = reader.read(buffer, position, buffer.length - position);
            if (read < 0) {
                throw new EOFException("The server has closed the connection");
            }
            position += read;
        }
        if (reader.read() != '\r' || reader.read() != '\n') {
            throw new MalformedReplyException("A string has the wrong length");
        }
        return buffer;
    }

    private List<Object> elements(String header, int factor, int depth) throws IOException {
        int count = length(header, Integer.MAX_VALUE / 2) * factor;
        var elements = new ArrayList<Object>(Math.min(count, 1024));
        for (int i = 0; i < count; i++) {
            elements.add(read(depth + 1));
        }
        return elements;
    }
}
