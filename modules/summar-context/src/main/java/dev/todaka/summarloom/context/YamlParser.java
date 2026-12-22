package dev.todaka.summarloom.context;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Parses the part of YAML that configuration files need into flat properties such as {@code a.b[0].c}.
 *
 * <p>Supports nested maps and lists, plain and quoted scalars, {@code [a, b]} lists, block scalars,
 * comments, and several documents. Everything else, such as anchors, tags, and flow maps, is an
 * error, so that nothing is silently misread.
 */
final class YamlParser {

    private record Line(int number, int indent, String text) {}

    private final String source;
    private final String[] rawLines;
    private int rawIndex;
    private Line current;
    private Map<String, String> properties = new LinkedHashMap<>();

    private YamlParser(String source, String text) {
        this.source = source;
        this.rawLines = text.split("\r\n|\r|\n", -1);
        advance();
    }

    /** Returns the properties of each document. */
    static List<Map<String, String>> parse(String source, String text) {
        var parser = new YamlParser(source, text.startsWith("\ufeff") ? text.substring(1) : text);
        var documents = new ArrayList<Map<String, String>>();
        while (true) {
            if (parser.current != null && !parser.isDocumentEnd()) {
                if (parser.isListItem(parser.current.text)) {
                    throw parser.error("The top level must be a map");
                }
                parser.map(parser.current.indent, "");
            }
            documents.add(parser.properties);
            if (parser.current == null) {
                return documents;
            }
            if (!parser.isDocumentEnd()) {
                throw parser.error("Unexpected indentation");
            }
            parser.properties = new LinkedHashMap<>();
            parser.advance();
        }
    }

    private boolean isDocumentEnd() {
        return current.indent == 0 && current.text.equals("---");
    }

    /** Moves to the next line that is neither empty nor a comment. */
    private void advance() {
        while (rawIndex < rawLines.length) {
            String raw = rawLines[rawIndex++];
            int indent = indentOf(raw);
            String text = stripComment(raw.substring(indent)).stripTrailing();
            if (!text.isEmpty()) {
                current = new Line(rawIndex, indent, text);
                if (text.startsWith("\t")) {
                    throw error("Tabs cannot be used for indentation");
                }
                return;
            }
        }
        current = null;
    }

    private static int indentOf(String line) {
        int indent = 0;
        while (indent < line.length() && line.charAt(indent) == ' ') {
            indent++;
        }
        return indent;
    }

    private static String stripComment(String text) {
        char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean startsToken = i == 0 || " \t[,".indexOf(text.charAt(i - 1)) >= 0;
            if (quote != 0) {
                if (c == '\\' && quote == '"') {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                }
            } else if ((c == '"' || c == '\'') && startsToken) {
                quote = c;
            } else if (c == '#' && (i == 0 || Character.isWhitespace(text.charAt(i - 1)))) {
                return text.substring(0, i);
            }
        }
        return text;
    }

    private boolean isListItem(String text) {
        return text.equals("-") || text.startsWith("- ");
    }

    private void map(int indent, String path) {
        while (current != null && current.indent == indent && !isDocumentEnd() && !isListItem(current.text)) {
            int colon = findColon(current.text);
            if (colon < 0) {
                throw error("Expected 'name: value'");
            }
            String key = scalar(current.text.substring(0, colon).strip());
            String value = current.text.substring(colon + 1).strip();
            String child = path.isEmpty() ? key : path + "." + key;
            if (value.isEmpty()) {
                advance();
                // A list may be indented like the name it belongs to
                boolean list = current != null && current.indent == indent && isListItem(current.text);
                if (current != null && (current.indent > indent || list)) {
                    node(child);
                } else {
                    put(child, "");
                }
            } else {
                inlineValue(child, value, indent);
            }
        }
        if (current != null && current.indent > indent) {
            throw error("Unexpected indentation");
        }
    }

    private void node(String path) {
        if (isListItem(current.text)) {
            list(current.indent, path);
        } else {
            map(current.indent, path);
        }
    }

    private void list(int indent, String path) {
        for (int i = 0; current != null && current.indent == indent && isListItem(current.text); i++) {
            String child = path + "[" + i + "]";
            String rest = current.text.substring(1);
            String value = rest.strip();
            if (value.isEmpty()) {
                advance();
                if (current != null && current.indent > indent) {
                    node(child);
                } else {
                    put(child, "");
                }
            } else if (isListItem(value) || findColon(value) >= 0) {
                // The item is a map or list that starts on the same line
                int column = indent + 1 + indentOf(rest);
                current = new Line(current.number, column, value);
                node(child);
            } else {
                inlineValue(child, value, indent);
            }
        }
        if (current != null && current.indent > indent) {
            throw error("Unexpected indentation");
        }
    }

    private void inlineValue(String path, String value, int indent) {
        if (value.startsWith("|") || value.startsWith(">")) {
            put(path, blockScalar(value, indent));
            advance();
            return;
        }
        if (value.startsWith("[")) {
            if (!value.endsWith("]")) {
                throw error("Lists in brackets must end on the same line");
            }
            var items = splitFlow(value.substring(1, value.length() - 1));
            for (int i = 0; i < items.size(); i++) {
                put(path + "[" + i + "]", scalar(items.get(i)));
            }
            if (items.isEmpty()) {
                put(path, "");
            }
        } else if (value.equals("{}")) {
            put(path, "");
        } else {
            put(path, scalar(value));
        }
        advance();
    }

    private List<String> splitFlow(String text) {
        var items = new ArrayList<String>();
        char quote = 0;
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == '\\' && quote == '"') {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                }
            } else if ((c == '"' || c == '\'') && text.substring(start, i).isBlank()) {
                quote = c;
            } else if ("[]{}".indexOf(c) >= 0 && text.substring(start, i).isBlank()) {
                throw error("Nested collections in brackets are not supported");
            } else if (c == ',') {
                items.add(text.substring(start, i).strip());
                start = i + 1;
            }
        }
        String last = text.substring(start).strip();
        if (!last.isEmpty()) {
            items.add(last);
        }
        return items;
    }

    private String blockScalar(String header, int parentIndent) {
        if (!header.matches("[|>][-+]?")) {
            throw error("Unsupported block scalar");
        }
        var lines = new ArrayList<String>();
        int indent = -1;
        while (rawIndex < rawLines.length) {
            String raw = rawLines[rawIndex];
            if (raw.isBlank()) {
                lines.add("");
            } else {
                int lineIndent = indentOf(raw);
                if (indent < 0) {
                    indent = lineIndent;
                }
                if (lineIndent <= parentIndent) {
                    break;
                }
                if (lineIndent < indent) {
                    throw error("Unexpected indentation in a block scalar");
                }
                lines.add(raw.substring(indent));
            }
            rawIndex++;
        }
        int trailing = 0;
        while (!lines.isEmpty() && lines.getLast().isEmpty()) {
            lines.removeLast();
            trailing++;
        }
        String text = header.charAt(0) == '|' ? String.join("\n", lines) : fold(lines);
        if (header.endsWith("-") || lines.isEmpty()) {
            return text;
        }
        return text + (header.endsWith("+") ? "\n".repeat(Math.max(1, trailing)) : "\n");
    }

    private static String fold(List<String> lines) {
        var text = new StringBuilder();
        boolean separate = false;
        for (String line : lines) {
            if (line.isEmpty()) {
                text.append('\n');
                separate = false;
            } else {
                text.append(separate ? " " : "").append(line);
                separate = true;
            }
        }
        return text.toString();
    }

    /** Finds the colon that ends a key: followed by a space or the end, and not inside quotes. */
    private static int findColon(String text) {
        int i = 0;
        if (text.charAt(0) == '"' || text.charAt(0) == '\'') {
            i = text.indexOf(text.charAt(0), 1) + 1;
            return i > 0 && text.substring(i).matches("\\s*:(\\s.*)?") ? text.indexOf(':', i) : -1;
        }
        if (text.charAt(0) == '[') {
            return -1;
        }
        for (; i < text.length(); i++) {
            if (text.charAt(i) == ':' && (i + 1 == text.length() || Character.isWhitespace(text.charAt(i + 1)))) {
                return i;
            }
        }
        return -1;
    }

    private String scalar(String text) {
        if (text.isEmpty()) {
            return "";
        }
        char first = text.charAt(0);
        if (first == '"' || first == '\'') {
            if (text.length() < 2 || text.charAt(text.length() - 1) != first) {
                throw error("Quoted text must end on the same line");
            }
            String content = text.substring(1, text.length() - 1);
            return first == '\'' ? singleQuoted(content) : doubleQuoted(content);
        }
        if ("&*!{}[]%@`|>".indexOf(first) >= 0) {
            throw error("Unsupported YAML syntax; quote the value if it is meant as text");
        }
        return text.equals("~") || text.equals("null") ? "" : text;
    }

    private String singleQuoted(String content) {
        if (content.replace("''", "").indexOf('\'') >= 0) {
            throw error("Quotes inside quoted text must be doubled");
        }
        return content.replace("''", "'");
    }

    private String doubleQuoted(String content) {
        var text = new StringBuilder();
        for (int i = 0; i < content.length(); i++) {
            char c = content.charAt(i);
            if (c == '"') {
                throw error("Quotes inside quoted text must be escaped");
            }
            if (c != '\\') {
                text.append(c);
                continue;
            }
            if (++i == content.length()) {
                throw error("Incomplete escape sequence");
            }
            switch (content.charAt(i)) {
                case '"' -> text.append('"');
                case '\\' -> text.append('\\');
                case '/' -> text.append('/');
                case 'n' -> text.append('\n');
                case 'r' -> text.append('\r');
                case 't' -> text.append('\t');
                case 'u' -> {
                    if (i + 4 >= content.length() || !content.substring(i + 1, i + 5).matches("[0-9a-fA-F]{4}")) {
                        throw error("Invalid unicode escape");
                    }
                    text.append((char) Integer.parseInt(content.substring(i + 1, i + 5), 16));
                    i += 4;
                }
                default -> throw error("Unsupported escape sequence");
            }
        }
        return text.toString();
    }

    private void put(String path, String value) {
        if (properties.putIfAbsent(path, value) != null) {
            throw error("Duplicate name " + path);
        }
    }

    private IllegalArgumentException error(String message) {
        int line = current == null ? rawLines.length : current.number;
        return new IllegalArgumentException(source + ", line " + line + ": " + message);
    }
}
