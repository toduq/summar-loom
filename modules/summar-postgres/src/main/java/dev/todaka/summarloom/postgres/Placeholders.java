package dev.todaka.summarloom.postgres;

import dev.todaka.summarloom.sql.SqlSyntax;

/**
 * Replaces question marks by the parameters of PostgreSQL, {@code $1} and so on. Two question marks
 * stand for one, because some operators contain it.
 */
record Placeholders(String sql, int count) {

    static Placeholders parse(String sql) {
        if (sql.indexOf('?') < 0) {
            return new Placeholders(sql, 0);
        }
        var result = new StringBuilder(sql.length() + 16);
        int count = 0;
        for (int i = 0; i < sql.length(); ) {
            int end = SqlSyntax.POSTGRESQL.skip(sql, i);
            if (end > i) {
                result.append(sql, i, end);
                i = end;
            } else if (sql.charAt(i) != '?') {
                result.append(sql.charAt(i++));
            } else if (sql.startsWith("??", i)) {
                result.append('?');
                i += 2;
            } else {
                result.append('$').append(++count);
                i++;
            }
        }
        return new Placeholders(result.toString(), count);
    }
}
