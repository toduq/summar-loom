package dev.todaka.summarloom.sql;

/** What a database takes for literals, quoted names, and comments, in which parameters are not replaced. */
public enum SqlSyntax {

    MYSQL {
        @Override
        public int skip(String sql, int start) {
            char c = sql.charAt(start);
            char next = charAt(sql, start + 1);
            if (c == '\'' || c == '"' || c == '`') {
                return skipQuoted(sql, start, c != '`');
            } else if (c == '#' || c == '-' && next == '-' && charAt(sql, start + 2) <= ' ') {
                return skipLine(sql, start);
            } else if (c == '/' && next == '*') {
                int end = sql.indexOf("*/", start + 2);
                return end < 0 ? sql.length() : end + 2;
            }
            return start;
        }
    },

    POSTGRESQL {
        @Override
        public int skip(String sql, int start) {
            char c = sql.charAt(start);
            char next = charAt(sql, start + 1);
            if (c == '\'' || c == '"') {
                // Backslashes are special only in literals such as E'\n'
                boolean escapes = c == '\'' && start > 0 && (sql.charAt(start - 1) | ' ') == 'e'
                        && !isIdentifierPart(charAt(sql, start - 2));
                return skipQuoted(sql, start, escapes);
            } else if (c == '-' && next == '-') {
                return skipLine(sql, start);
            } else if (c == '/' && next == '*') {
                return skipNestedComment(sql, start);
            } else if (c == '$' && !isIdentifierPart(charAt(sql, start - 1))) {
                return skipDollarQuoted(sql, start);
            }
            return start;
        }
    };

    /**
     * Returns the position after the literal, quoted name, or comment that starts at the position, or
     * the same position if none does.
     */
    public abstract int skip(String sql, int start);

    /** Returns 0 outside the text. */
    private static char charAt(String sql, int index) {
        return index >= 0 && index < sql.length() ? sql.charAt(index) : 0;
    }

    private static boolean isIdentifierPart(char c) {
        return c == '_' || c == '$' || c >= '0' && c <= '9' || (c | ' ') >= 'a' && (c | ' ') <= 'z' || c >= 0x80;
    }

    private static int skipQuoted(String sql, int start, boolean backslashEscapes) {
        char quote = sql.charAt(start);
        for (int i = start + 1; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (c == '\\' && backslashEscapes) {
                i++;
            } else if (c == quote) {
                if (charAt(sql, i + 1) != quote) {
                    return i + 1;
                }
                i++;
            }
        }
        return sql.length();
    }

    private static int skipLine(String sql, int start) {
        int end = sql.indexOf('\n', start);
        return end < 0 ? sql.length() : end;
    }

    private static int skipNestedComment(String sql, int start) {
        int depth = 0;
        for (int i = start; i < sql.length(); i++) {
            if (sql.startsWith("/*", i)) {
                depth++;
                i++;
            } else if (sql.startsWith("*/", i)) {
                i++;
                if (--depth == 0) {
                    return i + 1;
                }
            }
        }
        return sql.length();
    }

    /** Skips literals such as {@code $$text$$} and {@code $tag$text$tag$}, but not parameters such as $1. */
    private static int skipDollarQuoted(String sql, int start) {
        int i = start + 1;
        while (i < sql.length() && sql.charAt(i) != '$') {
            char c = sql.charAt(i);
            if (!isIdentifierPart(c) || i == start + 1 && c >= '0' && c <= '9') {
                return start;
            }
            i++;
        }
        if (i >= sql.length()) {
            return start;
        }
        String tag = sql.substring(start, i + 1);
        int end = sql.indexOf(tag, i + 1);
        return end < 0 ? sql.length() : end + tag.length();
    }
}
