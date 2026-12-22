package dev.todaka.summarloom.json;

import dev.todaka.summarloom.json.JsonValue.JsonArray;
import dev.todaka.summarloom.json.JsonValue.JsonBoolean;
import dev.todaka.summarloom.json.JsonValue.JsonNull;
import dev.todaka.summarloom.json.JsonValue.JsonNumber;
import dev.todaka.summarloom.json.JsonValue.JsonObject;
import dev.todaka.summarloom.json.JsonValue.JsonString;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;

/** A strict RFC 8259 parser. When a name occurs twice in an object, the last value wins. */
final class JsonParser {

    /** Converting decimal digits takes quadratic time, so the length of numbers must be limited. */
    private static final int MAX_NUMBER_LENGTH = 1000;

    private final String text;
    private final int maxDepth;
    private int position;

    private JsonParser(String text, int maxDepth) {
        this.text = text;
        this.maxDepth = maxDepth;
    }

    static JsonValue parse(String text, int maxDepth) {
        var parser = new JsonParser(text, maxDepth);
        JsonValue value = parser.value(0);
        parser.skipWhitespace();
        if (parser.position < text.length()) {
            throw parser.error("Unexpected content after the end of the document");
        }
        return value;
    }

    private JsonValue value(int depth) {
        if (depth > maxDepth) {
            throw error("Nesting is deeper than " + maxDepth);
        }
        skipWhitespace();
        return switch (peek()) {
            case '{' -> object(depth);
            case '[' -> array(depth);
            case '"' -> new JsonString(string());
            case 't' -> literal("true", new JsonBoolean(true));
            case 'f' -> literal("false", new JsonBoolean(false));
            case 'n' -> literal("null", new JsonNull());
            case '-', '0', '1', '2', '3', '4', '5', '6', '7', '8', '9' -> number();
            case -1 -> throw error("Unexpected end of input");
            default -> throw error("Unexpected character");
        };
    }

    private JsonObject object(int depth) {
        position++;
        var members = new LinkedHashMap<String, JsonValue>();
        skipWhitespace();
        if (accept('}')) {
            return new JsonObject(members);
        }
        do {
            skipWhitespace();
            if (peek() != '"') {
                throw error("Expected a property name");
            }
            String name = string();
            skipWhitespace();
            expect(':');
            members.put(name, value(depth + 1));
            skipWhitespace();
        } while (accept(','));
        expect('}');
        return new JsonObject(members);
    }

    private JsonArray array(int depth) {
        position++;
        var elements = new ArrayList<JsonValue>();
        skipWhitespace();
        if (accept(']')) {
            return new JsonArray(elements);
        }
        do {
            elements.add(value(depth + 1));
            skipWhitespace();
        } while (accept(','));
        expect(']');
        return new JsonArray(elements);
    }

    private JsonValue literal(String literal, JsonValue value) {
        if (!text.startsWith(literal, position)) {
            throw error("Unexpected character");
        }
        position += literal.length();
        return value;
    }

    private JsonNumber number() {
        int start = position;
        accept('-');
        if (!accept('0')) {
            digits();
        }
        if (accept('.')) {
            digits();
        }
        if (accept('e') || accept('E')) {
            if (!accept('+')) {
                accept('-');
            }
            digits();
        }
        if (position - start > MAX_NUMBER_LENGTH) {
            throw error("Number is longer than " + MAX_NUMBER_LENGTH + " characters");
        }
        try {
            return new JsonNumber(new BigDecimal(text.substring(start, position)));
        } catch (NumberFormatException _) {
            throw error("Number is out of range");
        }
    }

    private void digits() {
        int start = position;
        while (peek() >= '0' && peek() <= '9') {
            position++;
        }
        if (start == position) {
            throw error("Expected a digit");
        }
    }

    private String string() {
        int start = ++position;
        StringBuilder unescaped = null;
        while (true) {
            int c = peek();
            if (c == -1) {
                throw error("Unterminated string");
            }
            if (c < ' ') {
                throw error("Control characters in strings must be escaped");
            }
            if (c == '"') {
                String tail = text.substring(start, position++);
                return unescaped == null ? tail : unescaped.append(tail).toString();
            }
            if (c == '\\') {
                if (unescaped == null) {
                    unescaped = new StringBuilder();
                }
                unescaped.append(text, start, position++);
                unescaped.append(escape());
                start = position;
            } else {
                position++;
            }
        }
    }

    private char escape() {
        int c = peek();
        position++;
        return switch (c) {
            case '"', '\\', '/' -> (char) c;
            case 'b' -> '\b';
            case 'f' -> '\f';
            case 'n' -> '\n';
            case 'r' -> '\r';
            case 't' -> '\t';
            case 'u' -> {
                int value = 0;
                for (int i = 0; i < 4; i++) {
                    int digit = peek() < 128 ? Character.digit(peek(), 16) : -1;
                    if (digit < 0) {
                        throw error("Invalid unicode escape");
                    }
                    value = value * 16 + digit;
                    position++;
                }
                yield (char) value;
            }
            default -> throw error("Invalid escape sequence");
        };
    }

    private void skipWhitespace() {
        while (true) {
            int c = peek();
            if (c != ' ' && c != '\n' && c != '\r' && c != '\t') {
                return;
            }
            position++;
        }
    }

    private int peek() {
        return position < text.length() ? text.charAt(position) : -1;
    }

    private boolean accept(char expected) {
        if (peek() != expected) {
            return false;
        }
        position++;
        return true;
    }

    private void expect(char expected) {
        if (!accept(expected)) {
            throw error("Expected '" + expected + "'");
        }
    }

    private JsonException error(String message) {
        // The input itself stays out of the message because it may be confidential
        return new JsonException(message + " at offset " + Math.min(position, text.length()));
    }
}
