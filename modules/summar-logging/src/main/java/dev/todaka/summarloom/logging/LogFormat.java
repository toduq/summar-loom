package dev.todaka.summarloom.logging;

import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/** How messages are written. */
public enum LogFormat {

    /** For people: a line with the attributes at its end, followed by the stack trace. */
    TEXT {
        @Override
        String format(LogEvent event) {
            var out = new StringBuilder(256);
            out.append(TIMESTAMP.withZone(ZoneId.systemDefault()).format(event.timestamp()));
            out.append(' ').append(event.level()).repeat(' ', 5 - event.level().name().length()).append(" [");
            appendText(out, event.thread());
            out.append("] ");
            appendText(out, event.logger());
            out.append(" : ");
            appendText(out, event.message());
            event.allAttributes().forEach((key, value) -> {
                out.append(' ');
                appendWord(out, key);
                out.append('=');
                if (value instanceof CharSequence text) {
                    appendWord(out, text.toString());
                } else {
                    JsonText.append(out, value);
                }
            });
            out.append('\n');
            if (event.exception() != null) {
                appendText(out, event.stackTrace());
                out.append('\n');
            }
            return out.toString();
        }
    },

    /** A JSON object per line, as written by the Logstash encoder. Attributes are members of the object. */
    LOGSTASH {
        @Override
        String format(LogEvent event) {
            var fields = new LinkedHashMap<String, Object>();
            fields.put("@timestamp", utc(event));
            fields.put("@version", "1");
            fields.put("message", event.message());
            fields.put("logger_name", event.logger());
            fields.put("thread_name", event.thread());
            fields.put("level", event.level().name());
            fields.put("level_value", event.level() == Level.TRACE ? 5000 : event.level().ordinal() * 10_000);
            if (event.exception() != null) {
                fields.put("stack_trace", event.stackTrace());
            }
            return json(fields, event);
        }
    },

    /** A JSON object per line in the Elastic Common Schema. Attributes are members of the object. */
    ECS {
        @Override
        String format(LogEvent event) {
            var fields = new LinkedHashMap<String, Object>();
            fields.put("@timestamp", utc(event));
            fields.put("log", ordered("level", event.level().name(), "logger", event.logger()));
            fields.put("process", ordered("pid", PID, "thread", Map.of("name", event.thread())));
            fields.put("message", event.message());
            if (event.exception() != null) {
                var error = ordered("type", event.exception().getClass().getName(), "stack_trace", event.stackTrace());
                String message = message(event.exception());
                if (message != null) {
                    error.put("message", message);
                }
                fields.put("error", error);
            }
            fields.put("ecs", Map.of("version", "8.11"));
            return json(fields, event);
        }
    };

    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSSXXX");
    private static final long PID = ProcessHandle.current().pid();

    /** Returns the text including the line break at its end. */
    abstract String format(LogEvent event);

    private static String utc(LogEvent event) {
        return TIMESTAMP.withZone(ZoneOffset.UTC).format(event.timestamp());
    }

    private static Map<String, Object> ordered(String key1, Object value1, String key2, Object value2) {
        var map = new LinkedHashMap<String, Object>();
        map.put(key1, value1);
        map.put(key2, value2);
        return map;
    }

    private static String message(Throwable exception) {
        try {
            return exception.getMessage();
        } catch (RuntimeException _) {
            return null;
        }
    }

    private static String json(Map<String, Object> fields, LogEvent event) {
        event.allAttributes().forEach((key, value) -> {
            // An attribute must not be able to hide or forge a field such as the level
            String name = key;
            while (fields.containsKey(name)) {
                name += "_";
            }
            fields.put(name, value);
        });
        var out = new StringBuilder(512);
        JsonText.append(out, fields);
        return out.append('\n').toString();
    }

    /**
     * Appends a text that may contain input from users. Further lines are indented and control
     * characters are escaped, so that the input can neither imitate other messages nor control the
     * terminal.
     */
    private static void appendText(StringBuilder out, String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                out.append("\n    ");
            } else if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                // Part of the line break
            } else if (c != '\t' && Character.isISOControl(c)) {
                JsonText.appendEscaped(out, c);
            } else {
                out.append(c);
            }
        }
    }

    /** Appends the text in quotes, unless it is clear without them where it ends. */
    private static void appendWord(StringBuilder out, String text) {
        boolean plain = !text.isEmpty() && text.chars()
                .noneMatch(c -> c <= ' ' || c == '"' || c == '=' || c == '\\' || Character.isISOControl(c));
        if (plain) {
            out.append(text);
        } else {
            JsonText.append(out, text);
        }
    }
}
