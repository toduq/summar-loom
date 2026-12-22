package dev.todaka.summarloom.sql;

import dev.todaka.summarloom.core.Deadline;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** Records what happens on its connections, and answers queries with fixed rows. */
class FakeDatabase implements ConnectionFactory {

    final List<String> log = Collections.synchronizedList(new ArrayList<>());
    final AtomicInteger open = new AtomicInteger();
    final AtomicInteger maxOpen = new AtomicInteger();
    final AtomicInteger opened = new AtomicInteger();
    volatile RuntimeException connectFailure;
    volatile RuntimeException commitFailure;
    volatile boolean valid = true;
    List<String> columns = List.of("value");
    List<List<Object>> rows = List.of();

    @Override
    public Connection connect(Deadline deadline) {
        if (connectFailure != null) {
            throw connectFailure;
        }
        int id = opened.incrementAndGet();
        maxOpen.accumulateAndGet(open.incrementAndGet(), Math::max);
        return new FakeConnection(id);
    }

    @Override
    public SqlSyntax syntax() {
        return SqlSyntax.MYSQL;
    }

    class FakeConnection implements Connection {
        final int id;
        final AtomicInteger users = new AtomicInteger();
        boolean transaction;
        boolean broken;
        boolean closed;

        FakeConnection(int id) {
            this.id = id;
        }

        private void run(String entry) {
            if (users.incrementAndGet() != 1) {
                throw new AssertionError("Used by two threads at once");
            }
            log.add(id + ":" + entry);
            users.decrementAndGet();
        }

        @Override
        public ResultSet query(String sql, List<?> parameters, Duration timeout) {
            run(sql + parameters);
            return new ResultSet() {
                private int row = -1;

                @Override
                public boolean next() {
                    return ++row < rows.size();
                }

                @Override
                public int getColumnCount() {
                    return columns.size();
                }

                @Override
                public String getColumnLabel(int column) {
                    return columns.get(column - 1);
                }

                @Override
                protected Object value(int column) {
                    return rows.get(row).get(column - 1);
                }

                @Override
                public void close() {
                    run("close result");
                }
            };
        }

        @Override
        public UpdateResult update(String sql, List<?> parameters, Duration timeout) {
            run(sql + parameters);
            if (sql.equals("break")) {
                broken = true;
                throw new DataAccessResourceFailureException("lost", null);
            }
            return new UpdateResult(1, List.of());
        }

        @Override
        public UpdateResult updateReturningKeys(String sql, List<?> parameters, List<String> keyColumns,
                Duration timeout) {
            run(sql + parameters + keyColumns);
            return new UpdateResult(1, List.of(keyColumns.isEmpty() ? Map.of("a", 1, "b", 2) : Map.of("id", 42L)));
        }

        @Override
        public void begin(Isolation isolation, boolean readOnly) {
            run("begin " + isolation + (readOnly ? " read only" : ""));
            transaction = true;
        }

        @Override
        public void commit() {
            run("commit");
            if (commitFailure != null) {
                broken = true;
                throw commitFailure;
            }
            transaction = false;
        }

        @Override
        public void rollback() {
            run("rollback");
            transaction = false;
        }

        @Override
        public boolean isReusable() {
            return !transaction && !broken && !closed;
        }

        @Override
        public boolean isValid(Duration timeout) {
            return valid && !closed;
        }

        @Override
        public void abort() {
            close();
        }

        @Override
        public void close() {
            if (!closed) {
                closed = true;
                open.decrementAndGet();
            }
        }
    }
}
