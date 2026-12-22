package dev.todaka.summarloom.logging;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Collection;
import java.util.Map;

/**
 * Writes the values of attributes as JSON. Unlike summar-json it accepts every object without an
 * exception, and does not look into beans, which may contain secrets that toString() hides.
 */
final class JsonText {

    private static final int MAX_DEPTH = 16;
    private static final String HEX = "0123456789abcdef";

    private JsonText() {}

    static void append(StringBuilder out, Object value) {
        append(out, value, 0);
    }

    private static void append(StringBuilder out, Object value, int depth) {
        int start = out.length();
        try {
            switch (value) {
                case null -> out.append("null");
                case Boolean b -> out.append(b.booleanValue());
                case Double d when Double.isFinite(d) -> out.append(d.doubleValue());
                case Float f when Float.isFinite(f) -> out.append(f.floatValue());
                case Integer n -> out.append(n.intValue());
                case Long n -> out.append(n.longValue());
                case Short n -> out.append(n.intValue());
                case Byte n -> out.append(n.intValue());
                case BigInteger n when n.getClass() == BigInteger.class -> out.append(n);
                case BigDecimal n when n.getClass() == BigDecimal.class -> out.append(n);
                case Map<?, ?> _ when depth >= MAX_DEPTH -> string(out, "...");
                case Collection<?> _ when depth >= MAX_DEPTH -> string(out, "...");
                case Object[] _ when depth >= MAX_DEPTH -> string(out, "...");
                case Map<?, ?> map -> {
                    out.append('{');
                    boolean first = true;
                    for (Map.Entry<?, ?> entry : map.entrySet()) {
                        if (!first) {
                            out.append(',');
                        }
                        string(out, String.valueOf(entry.getKey()));
                        out.append(':');
                        append(out, entry.getValue(), depth + 1);
                        first = false;
                    }
                    out.append('}');
                }
                case Collection<?> collection -> {
                    out.append('[');
                    boolean first = true;
                    for (Object element : collection) {
                        if (!first) {
                            out.append(',');
                        }
                        append(out, element, depth + 1);
                        first = false;
                    }
                    out.append(']');
                }
                case Object array when array.getClass().isArray() -> {
                    out.append('[');
                    for (int i = 0; i < Array.getLength(array); i++) {
                        if (i > 0) {
                            out.append(',');
                        }
                        append(out, Array.get(array, i), depth + 1);
                    }
                    out.append(']');
                }
                default -> string(out, String.valueOf(value.toString()));
            }
        } catch (RuntimeException e) {
            // For example from toString(), or because another thread modifies the collection
            out.setLength(start);
            string(out, "(" + e.getClass().getName() + ")");
        }
    }

    private static void string(StringBuilder out, String value) {
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (Character.isISOControl(c)) {
                        appendEscaped(out, c);
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }

    /** Appends a control character, all of which are below 256. */
    static void appendEscaped(StringBuilder out, char c) {
        out.append("\\u00").append(HEX.charAt(c >> 4)).append(HEX.charAt(c & 15));
    }
}
