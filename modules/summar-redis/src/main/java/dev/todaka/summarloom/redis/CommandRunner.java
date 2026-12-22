package dev.todaka.summarloom.redis;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** Decides when the commands of a template run: immediately, or together with others. */
interface CommandRunner {

    /** Returns the converted reply, or null if the command runs later. */
    <T> T run(Command command, Function<Object, T> converter);

    /** Whether replies are available immediately. */
    default boolean isImmediate() {
        return true;
    }

    /** Runs every command immediately. */
    record Immediate(CommandExecutor executor) implements CommandRunner {
        @Override
        public <T> T run(Command command, Function<Object, T> converter) {
            return Replies.convert(executor.execute(command), converter);
        }
    }

    /** Collects commands and the conversions of their replies. */
    final class Queue implements CommandRunner {
        private final List<Command> commands = new ArrayList<>();
        private final List<Function<Object, ?>> converters = new ArrayList<>();

        @Override
        public <T> T run(Command command, Function<Object, T> converter) {
            if (!command.blocking().isZero()) {
                throw new IllegalStateException(command + " cannot wait in a pipeline or transaction");
            }
            commands.add(command);
            converters.add(converter);
            return null;
        }

        @Override
        public boolean isImmediate() {
            return false;
        }

        List<Command> commands() {
            return commands;
        }

        List<Object> convert(List<Object> replies) {
            var results = new ArrayList<Object>();
            for (int i = 0; i < replies.size(); i++) {
                results.add(Replies.convert(replies.get(i), converters.get(i)));
            }
            return results;
        }
    }

    /** Runs commands immediately, except those between MULTI and EXEC. */
    final class Session implements CommandRunner, AutoCloseable {
        private final CommandExecutor executor;
        private final Immediate immediate;
        private CommandExecutor.Watch watch;
        private Queue transaction;

        Session(CommandExecutor executor) {
            this.executor = executor;
            this.immediate = new Immediate(executor);
        }

        @Override
        public <T> T run(Command command, Function<Object, T> converter) {
            if (transaction != null) {
                return transaction.run(command, converter);
            }
            return watch != null ? Replies.convert(watch.execute(command), converter) : immediate.run(command, converter);
        }

        @Override
        public boolean isImmediate() {
            return transaction == null;
        }

        void watch(List<byte[]> keys) {
            if (transaction != null) {
                throw new IllegalStateException("watch() must be called before multi()");
            }
            if (watch == null) {
                watch = executor.watch(keys);
            } else {
                watch.add(keys);
            }
        }

        void unwatch() {
            if (watch != null) {
                var current = watch;
                watch = null;
                current.close();
            }
        }

        void multi() {
            if (transaction != null) {
                throw new IllegalStateException("multi() was called twice");
            }
            transaction = new Queue();
        }

        List<Object> exec() {
            Queue queue = endTransaction();
            if (queue.commands().isEmpty()) {
                unwatch();
                return List.of();
            }
            List<Object> replies;
            if (watch == null) {
                replies = executor.transaction(queue.commands());
            } else {
                var current = watch;
                watch = null;
                try (current) {
                    replies = current.run(queue.commands());
                }
            }
            return replies == null ? List.of() : queue.convert(replies);
        }

        void discard() {
            endTransaction();
            unwatch();
        }

        private Queue endTransaction() {
            if (transaction == null) {
                throw new IllegalStateException("multi() must be called first");
            }
            Queue queue = transaction;
            transaction = null;
            return queue;
        }

        @Override
        public void close() {
            transaction = null;
            unwatch();
        }
    }
}
