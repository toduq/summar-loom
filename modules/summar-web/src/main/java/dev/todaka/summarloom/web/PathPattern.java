package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.HttpProtocolException;
import dev.todaka.summarloom.http.HttpStatus;
import dev.todaka.summarloom.http.codec.PercentCodec;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A pattern such as {@code /users/{id}}. Supports {@code {name:regex}}, {@code *} within a segment,
 * and at the end {@code /**} or {@code /{*name}} for any number of segments.
 */
final class PathPattern implements Comparable<PathPattern> {

    private sealed interface Segment {
        /** Lower ranks are more specific. */
        int rank();
    }

    private record Literal(String text) implements Segment {
        @Override
        public int rank() {
            return 0;
        }
    }

    private record Expression(Pattern regex, List<String> variables, boolean restricted) implements Segment {
        @Override
        public int rank() {
            return restricted ? 1 : variables.isEmpty() ? 3 : 2;
        }
    }

    /** Matches all remaining segments. The variable may be null. */
    private record Rest(String variable) implements Segment {
        @Override
        public int rank() {
            return 4;
        }
    }

    private final String text;
    private final List<Segment> segments;

    private PathPattern(String text, List<Segment> segments) {
        this.text = text;
        this.segments = segments;
    }

    static PathPattern parse(String text) {
        String path = text.startsWith("/") ? text : "/" + text;
        var segments = new ArrayList<Segment>();
        var names = new HashSet<String>();
        int depth = 0;
        int start = 1;
        for (int i = 1; i <= path.length(); i++) {
            char c = i < path.length() ? path.charAt(i) : '/';
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
            } else if (c == '/' && depth <= 0 || i == path.length()) {
                if (!segments.isEmpty() && segments.getLast() instanceof Rest) {
                    throw invalid(text, "nothing can follow a pattern for the rest of the path");
                }
                segments.add(parseSegment(text, path.substring(start, i), names));
                start = i + 1;
            }
        }
        if (depth != 0) {
            throw invalid(text, "unbalanced braces");
        }
        return new PathPattern(path, List.copyOf(segments));
    }

    private static Segment parseSegment(String text, String segment, HashSet<String> names) {
        if (segment.equals("**")) {
            return new Rest(null);
        }
        if (segment.startsWith("{*") && segment.endsWith("}")) {
            return new Rest(variable(text, segment.substring(2, segment.length() - 1), names));
        }
        if (segment.indexOf('{') < 0 && segment.indexOf('*') < 0) {
            return new Literal(segment);
        }
        var regex = new StringBuilder();
        var variables = new ArrayList<String>();
        boolean restricted = false;
        for (int i = 0; i < segment.length(); i++) {
            char c = segment.charAt(i);
            if (c == '*') {
                regex.append(".*");
            } else if (c == '{') {
                int end = closingBrace(segment, i);
                String content = segment.substring(i + 1, end);
                int colon = content.indexOf(':');
                String name = variable(text, colon < 0 ? content : content.substring(0, colon), names);
                // Named groups cannot be used, because Java names may contain other characters
                regex.append("(?<v").append(variables.size()).append('>')
                        .append(colon < 0 ? ".+" : content.substring(colon + 1)).append(')');
                variables.add(name);
                restricted |= colon >= 0;
                i = end;
            } else {
                regex.append(Pattern.quote(String.valueOf(c)));
                restricted = true;
            }
        }
        return new Expression(Pattern.compile(regex.toString(), Pattern.DOTALL), List.copyOf(variables), restricted);
    }

    private static int closingBrace(String segment, int start) {
        int depth = 0;
        for (int i = start; i < segment.length(); i++) {
            if (segment.charAt(i) == '{') {
                depth++;
            } else if (segment.charAt(i) == '}' && --depth == 0) {
                return i;
            }
        }
        throw invalid(segment, "unbalanced braces");
    }

    private static String variable(String text, String name, HashSet<String> names) {
        if (name.isEmpty() || !names.add(name)) {
            throw invalid(text, "variables need distinct names");
        }
        return name;
    }

    private static IllegalArgumentException invalid(String text, String reason) {
        return new IllegalArgumentException("Invalid path pattern \"" + text + "\": " + reason);
    }

    /** Appends another pattern, as a method mapping is appended to that of its class. */
    static String join(String prefix, String path) {
        if (prefix.isEmpty() || path.isEmpty()) {
            return prefix + path;
        }
        String base = prefix.endsWith("/") ? prefix.substring(0, prefix.length() - 1) : prefix;
        return path.startsWith("/") ? base + path : base + "/" + path;
    }

    /**
     * Splits an encoded path into decoded segments. Paths that a proxy in front of the server could
     * understand differently, such as those with "..", are rejected.
     */
    static List<String> split(String path) throws HttpProtocolException {
        var segments = new ArrayList<String>();
        for (String encoded : path.substring(1).split("/", -1)) {
            String segment;
            try {
                segment = PercentCodec.decode(encoded, false);
            } catch (IllegalArgumentException _) {
                throw new HttpProtocolException(HttpStatus.BAD_REQUEST, "Malformed path");
            }
            if (segment.equals(".") || segment.equals("..")
                    || segment.chars().anyMatch(c -> c == '/' || c == '\\' || Character.isISOControl(c))) {
                throw new HttpProtocolException(HttpStatus.BAD_REQUEST, "Path is not normalized");
            }
            segments.add(segment);
        }
        return segments;
    }

    /** Returns the variables, or null if the path does not match. */
    Map<String, String> match(List<String> path) {
        var variables = new HashMap<String, String>();
        for (int i = 0; i < segments.size(); i++) {
            Segment segment = segments.get(i);
            if (segment instanceof Rest(String variable)) {
                if (variable != null) {
                    variables.put(variable, i < path.size() ? "/" + String.join("/", path.subList(i, path.size())) : "");
                }
                return variables;
            }
            if (i >= path.size()) {
                return null;
            }
            String value = path.get(i);
            switch (segment) {
                case Literal literal -> {
                    if (!literal.text.equals(value)) {
                        return null;
                    }
                }
                case Expression expression -> {
                    Matcher matcher = expression.regex.matcher(value);
                    if (value.isEmpty() || !matcher.matches()) {
                        return null;
                    }
                    for (int v = 0; v < expression.variables.size(); v++) {
                        variables.put(expression.variables.get(v), matcher.group("v" + v));
                    }
                }
                case Rest _ -> throw new AssertionError();
            }
        }
        return path.size() == segments.size() ? variables : null;
    }

    /** Sorts more specific patterns first. */
    @Override
    public int compareTo(PathPattern other) {
        for (int i = 0; i < Math.min(segments.size(), other.segments.size()); i++) {
            int comparison = Integer.compare(segments.get(i).rank(), other.segments.get(i).rank());
            if (comparison != 0) {
                return comparison;
            }
        }
        return Integer.compare(other.segments.size(), segments.size());
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof PathPattern pattern && text.equals(pattern.text);
    }

    @Override
    public int hashCode() {
        return text.hashCode();
    }

    @Override
    public String toString() {
        return text;
    }
}
