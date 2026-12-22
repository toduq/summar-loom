package dev.todaka.summarloom.context;

import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Properties from one origin, stored under their canonical names: lower case, without dashes and
 * underscores, and with indexes written as {@code list.0}.
 */
final class PropertySource {

    /** @param name the original name, with indexes written as in canonical names */
    record Entry(String name, String value) {}

    private static final Pattern INDEX = Pattern.compile("\\[(\\d+)]");

    private final NavigableMap<String, Entry> entries = new TreeMap<>();

    static PropertySource of(Map<String, String> properties) {
        var source = new PropertySource();
        properties.forEach(source::put);
        return source;
    }

    static PropertySource ofEnvironmentVariables(Map<String, String> variables) {
        var source = new PropertySource();
        variables.forEach((name, value) -> source.put(name.toLowerCase(Locale.ROOT).replace('_', '.'), value));
        return source;
    }

    void put(String name, String value) {
        String normalized = INDEX.matcher(name).replaceAll(".$1");
        entries.put(canonical(name), new Entry(normalized, value));
    }

    static String canonical(String name) {
        return INDEX.matcher(name).replaceAll(".$1").replace("-", "").replace("_", "").toLowerCase(Locale.ROOT);
    }

    String get(String canonicalName) {
        Entry entry = entries.get(canonicalName);
        return entry == null ? null : entry.value();
    }

    /** Returns the entries whose names begin with the canonical prefix and a dot. */
    Map<String, Entry> below(String canonicalPrefix) {
        // '/' is the character after '.'
        return canonicalPrefix.isEmpty() ? entries
                : entries.subMap(canonicalPrefix + ".", true, canonicalPrefix + "/", false);
    }
}
