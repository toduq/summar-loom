package dev.todaka.summarloom.context;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** An amount of data, configured as {@code 512}, {@code 8KB}, or {@code 2MB}. */
public record DataSize(long toBytes) {

    private static final Pattern FORMAT = Pattern.compile("(\\d+)\\s*(B|KB|MB|GB)?");

    public static DataSize parse(String text) {
        Matcher matcher = FORMAT.matcher(text.strip());
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Invalid data size: " + text);
        }
        long factor = switch (matcher.group(2)) {
            case "KB" -> 1L << 10;
            case "MB" -> 1L << 20;
            case "GB" -> 1L << 30;
            case null, default -> 1;
        };
        return new DataSize(Math.multiplyExact(Long.parseLong(matcher.group(1)), factor));
    }
}
