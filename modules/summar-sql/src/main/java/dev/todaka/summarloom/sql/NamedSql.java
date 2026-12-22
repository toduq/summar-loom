package dev.todaka.summarloom.sql;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * A statement with parameters such as {@code :name}, which are replaced by question marks. Literals,
 * quoted names, and comments are left alone.
 */
final class NamedSql {

    /** The text between the parameters; one element more than there are names. */
    private final List<String> parts = new ArrayList<>();
    private final List<String> names = new ArrayList<>();

    private NamedSql() {}

    /** @param backslashEscapes whether to follow the rules of MySQL, which also differ for comments */
    static NamedSql parse(String sql, boolean backslashEscapes) {
        var parsed = new NamedSql();
        int start = 0;
        int i = 0;
        while (i < sql.length()) {
            char c = sql.charAt(i);
            char next = i + 1 < sql.length() ? sql.charAt(i + 1) : 0;
            if (c == '\'' || c == '"' || c == '`') {
                i = skipQuoted(sql, i, backslashEscapes && c != '`');
            } else if (c == '#' && backslashEscapes || c == '-' && next == '-'
                    && (!backslashEscapes || i + 2 >= sql.length() || sql.charAt(i + 2) <= ' ')) {
                int end = sql.indexOf('\n', i);
                i = end < 0 ? sql.length() : end;
            } else if (c == '/' && next == '*') {
                int end = sql.indexOf("*/", i + 2);
                i = end < 0 ? sql.length() : end + 2;
            } else if (c == ':' && next == ':') {
                // A cast in PostgreSQL
                i += 2;
            } else if (c == ':' && Character.isJavaIdentifierStart(next)) {
                int end = i + 1;
                while (end < sql.length() && Character.isJavaIdentifierPart(sql.charAt(end))) {
                    end++;
                }
                parsed.parts.add(sql.substring(start, i));
                parsed.names.add(sql.substring(i + 1, end));
                start = end;
                i = end;
            } else {
                i++;
            }
        }
        parsed.parts.add(sql.substring(start));
        return parsed;
    }

    private static int skipQuoted(String sql, int start, boolean backslashEscapes) {
        char quote = sql.charAt(start);
        for (int i = start + 1; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '\\' && backslashEscapes) {
                i++;
            } else if (c == quote) {
                // A doubled quote starts another literal right away, which has the same effect
                return i + 1;
            }
        }
        return sql.length();
    }

    /**
     * Builds the statement for the values. Collections are expanded, as in {@code IN (:ids)}.
     *
     * @param target receives the values in the order of the question marks
     */
    String expand(Map<String, ?> values, List<Object> target) {
        for (String name : values.keySet()) {
            if (!names.contains(name)) {
                throw new InvalidDataAccessApiUsageException("The statement has no parameter ':" + name + "'", null);
            }
        }
        var sql = new StringBuilder(parts.getFirst());
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i);
            Object value = values.get(name);
            if (value == null && !values.containsKey(name)) {
                throw new InvalidDataAccessApiUsageException("No value for parameter ':" + name + "'", null);
            }
            if (value instanceof Collection<?> collection) {
                if (collection.isEmpty()) {
                    throw new InvalidDataAccessApiUsageException("Parameter ':" + name
                            + "' is an empty collection, which SQL does not allow", null);
                }
                sql.append(String.join(", ", Collections.nCopies(collection.size(), "?")));
                target.addAll(collection);
            } else {
                sql.append('?');
                target.add(value);
            }
            sql.append(parts.get(i + 1));
        }
        return sql.toString();
    }
}
