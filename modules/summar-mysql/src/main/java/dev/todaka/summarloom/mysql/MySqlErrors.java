package dev.todaka.summarloom.mysql;

import dev.todaka.summarloom.sql.BadSqlGrammarException;
import dev.todaka.summarloom.sql.CannotAcquireLockException;
import dev.todaka.summarloom.sql.DataAccessException;
import dev.todaka.summarloom.sql.DataAccessResourceFailureException;
import dev.todaka.summarloom.sql.DataIntegrityViolationException;
import dev.todaka.summarloom.sql.DuplicateKeyException;
import dev.todaka.summarloom.sql.PermissionDeniedDataAccessException;
import dev.todaka.summarloom.sql.QueryTimeoutException;
import dev.todaka.summarloom.sql.UncategorizedSqlException;
import java.util.regex.Pattern;

/** Selects the exception for an error of the server. */
final class MySqlErrors {

    static final int DEADLOCK = 1213;
    static final int LOCK_WAIT_TIMEOUT = 1205;

    /** A quoted value that is followed by the name of the key, column, or function. */
    private static final Pattern VALUE_BEFORE_NAME = Pattern.compile("'.*'(?= for (?:key|column|function) )", Pattern.DOTALL);
    private static final Pattern QUOTED = Pattern.compile("'.*", Pattern.DOTALL);

    private MySqlErrors() {}

    static DataAccessException translate(int code, String state, String text) {
        String message = withoutValues(code, text);
        return switch (code) {
            case 1022, 1062, 1586 -> new DuplicateKeyException(message, state, code);
            case 1048, 1216, 1217, 1264, 1265, 1364, 1366, 1406, 1451, 1452, 1557, 3819 ->
                    new DataIntegrityViolationException(message, state, code);
            case 1044, 1045, 1142, 1143, 1227, 1370 -> new PermissionDeniedDataAccessException(message, state, code);
            case LOCK_WAIT_TIMEOUT, DEADLOCK, 3572 -> new CannotAcquireLockException(message, state, code);
            case 1317, 3024 -> new QueryTimeoutException(message, state, code);
            case 1040, 1053, 1129, 1130, 1203, 1226, 1927, 4031 ->
                    new DataAccessResourceFailureException(message, state, code);
            default -> switch (state.length() < 2 ? "" : state.substring(0, 2)) {
                case "08" -> new DataAccessResourceFailureException(message, state, code);
                case "22", "23" -> new DataIntegrityViolationException(message, state, code);
                case "40" -> new CannotAcquireLockException(message, state, code);
                case "42" -> new BadSqlGrammarException(message, state, code);
                default -> new UncategorizedSqlException(message, state, code);
            };
        };
    }

    /** Removes the values of parameters and rows, which the server quotes in some messages. */
    private static String withoutValues(int code, String message) {
        return switch (code) {
            // Such as: Duplicate entry 'x' for key 'user.email'. The value may contain quotes itself
            case 1062, 1292, 1300, 1366, 1367, 1411, 1525, 1569, 1586, 1690, 1761, 1762 -> {
                var matcher = VALUE_BEFORE_NAME.matcher(message);
                // Without a known end, such as in other languages, nothing after the first quote is certain
                yield matcher.find() ? matcher.replaceFirst("'...'") : QUOTED.matcher(message).replaceFirst("'...'");
            }
            case 1526 -> "Table has no partition for the value";
            default -> message;
        };
    }

    /** Whether the server closes the connection after reporting the error. */
    static boolean isFatal(int code) {
        return code == 1053 || code == 1927 || code == 4031;
    }
}
