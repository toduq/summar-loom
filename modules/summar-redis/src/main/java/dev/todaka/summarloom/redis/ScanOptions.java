package dev.todaka.summarloom.redis;

/**
 * Which elements to return, and how many the server looks at in one step.
 *
 * @param pattern such as {@code user:*}, or null for all
 * @param count a hint for the server, or 0
 */
public record ScanOptions(String pattern, long count) {

    public static final ScanOptions NONE = new ScanOptions(null, 0);

    public static Builder scanOptions() {
        return new Builder();
    }

    Command applyTo(Command command) {
        if (pattern != null) {
            command.arg("MATCH").arg(pattern);
        }
        if (count > 0) {
            command.arg("COUNT").arg(count);
        }
        return command;
    }

    public static final class Builder {
        private String pattern;
        private long count;

        private Builder() {}

        public Builder match(String pattern) {
            this.pattern = pattern;
            return this;
        }

        public Builder count(long count) {
            this.count = count;
            return this;
        }

        public ScanOptions build() {
            return new ScanOptions(pattern, count);
        }
    }
}
