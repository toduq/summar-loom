package dev.todaka.summarloom.http.codec;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Strict percent-decoding. Malformed input is rejected with {@link IllegalArgumentException}. */
public final class PercentCodec {

    private PercentCodec() {}

    public static String decode(String text, boolean plusIsSpace) {
        if (text.indexOf('%') < 0 && !(plusIsSpace && text.indexOf('+') >= 0)) {
            return text;
        }
        byte[] input = text.getBytes(StandardCharsets.UTF_8);
        ByteBuffer output = ByteBuffer.allocate(input.length);
        for (int i = 0; i < input.length; i++) {
            if (input[i] == '%') {
                if (i + 2 >= input.length) {
                    throw new IllegalArgumentException("Incomplete percent-encoding");
                }
                output.put((byte) (hex(input[i + 1]) * 16 + hex(input[i + 2])));
                i += 2;
            } else {
                output.put(plusIsSpace && input[i] == '+' ? (byte) ' ' : input[i]);
            }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(output.flip()).toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("Percent-encoded text is not valid UTF-8", e);
        }
    }

    private static int hex(byte b) {
        int digit = b < 0 ? -1 : Character.digit(b, 16);
        if (digit < 0) {
            throw new IllegalArgumentException("Invalid percent-encoding");
        }
        return digit;
    }

    /** Adds the parameters of a query string or an URL-encoded form to the map. */
    public static void parseParameters(String text, Map<String, List<String>> parameters, int maxCount) {
        int count = parameters.values().stream().mapToInt(List::size).sum();
        for (int start = 0; start < text.length(); ) {
            int end = text.indexOf('&', start);
            if (end < 0) {
                end = text.length();
            }
            if (end > start) {
                if (++count > maxCount) {
                    throw new IllegalArgumentException("More than " + maxCount + " parameters");
                }
                String pair = text.substring(start, end);
                int equals = pair.indexOf('=');
                String name = decode(equals < 0 ? pair : pair.substring(0, equals), true);
                String value = equals < 0 ? "" : decode(pair.substring(equals + 1), true);
                parameters.computeIfAbsent(name, _ -> new ArrayList<>(1)).add(value);
            }
            start = end + 1;
        }
    }

    public static Map<String, List<String>> parseParameters(String text, int maxCount) {
        var parameters = new LinkedHashMap<String, List<String>>();
        parseParameters(text, parameters, maxCount);
        return parameters;
    }
}
