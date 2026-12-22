package dev.todaka.summarloom.postgres;

import dev.todaka.summarloom.sql.BadSqlGrammarException;
import dev.todaka.summarloom.sql.CannotAcquireLockException;
import dev.todaka.summarloom.sql.DataAccessException;
import dev.todaka.summarloom.sql.DataAccessResourceFailureException;
import dev.todaka.summarloom.sql.DataIntegrityViolationException;
import dev.todaka.summarloom.sql.DuplicateKeyException;
import dev.todaka.summarloom.sql.PermissionDeniedDataAccessException;
import dev.todaka.summarloom.sql.QueryTimeoutException;
import dev.todaka.summarloom.sql.UncategorizedSqlException;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Selects the exception for an error of the server. */
final class PostgresErrors {

    private static final Pattern QUOTED = Pattern.compile("\".*\"", Pattern.DOTALL);

    private PostgresErrors() {}

    /** An error report of the server, by the codes of its fields. */
    static Map<Character, String> read(byte[] message) throws MalformedMessageException {
        var fields = new HashMap<Character, String>();
        var in = new MessageReader(message);
        for (int code = in.uint8(); code != 0; code = in.uint8()) {
            fields.put((char) code, in.string());
        }
        return fields;
    }

    /** The message does not contain values, neither those of parameters nor those stored in the database. */
    static DataAccessException translate(Map<Character, String> fields) {
        String state = fields.getOrDefault('C', "XX000");
        String message = fields.getOrDefault('M', "Unknown error");
        // The details (field D) are left out, because they quote the key or even the whole row
        if (state.startsWith("22")) {
            // Such as: invalid input syntax for type integer: "x". The value may contain quotes itself
            message = QUOTED.matcher(message).replaceAll("\"...\"");
        }
        return switch (state) {
            case "23505", "23P01" -> new DuplicateKeyException(message, state, 0);
            case "42501" -> new PermissionDeniedDataAccessException(message, state, 0);
            case "55P03" -> new CannotAcquireLockException(message, state, 0);
            case "57014" -> new QueryTimeoutException(message, state, 0);
            default -> switch (state.length() < 2 ? "" : state.substring(0, 2)) {
                case "08", "53", "57" -> new DataAccessResourceFailureException(message, state, 0);
                case "22", "23" -> new DataIntegrityViolationException(message, state, 0);
                case "28" -> new PermissionDeniedDataAccessException(message, state, 0);
                case "40" -> new CannotAcquireLockException(message, state, 0);
                case "42", "3F" -> new BadSqlGrammarException(message, state, 0);
                default -> new UncategorizedSqlException(message, state, 0);
            };
        };
    }

    /** Whether the server closes the connection after reporting the error. */
    static boolean isFatal(Map<Character, String> fields) {
        String severity = fields.getOrDefault('V', "");
        return severity.equals("FATAL") || severity.equals("PANIC");
    }

    /**
     * Whether a prepared statement no longer works, for example because the table has changed. The
     * server reports this before running the statement.
     */
    static boolean isStaleStatement(DataAccessException e) {
        return "26000".equals(e.getSqlState())
                || "0A000".equals(e.getSqlState()) && e.getMessage().contains("cached plan");
    }
}
