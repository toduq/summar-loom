package dev.todaka.summarloom.postgres;

import dev.todaka.summarloom.core.Deadline;
import dev.todaka.summarloom.sql.Connection;
import dev.todaka.summarloom.sql.ConnectionFactory;
import dev.todaka.summarloom.sql.Driver;
import dev.todaka.summarloom.sql.SqlSyntax;

/** Connects to PostgreSQL with URLs such as {@code jdbc:postgresql://localhost:5432/test}. */
public final class PostgresDriver implements Driver {

    @Override
    public boolean acceptsUrl(String url) {
        return PostgresOptions.acceptsUrl(url);
    }

    @Override
    public ConnectionFactory configure(String url, String username, String password) {
        PostgresOptions options = PostgresOptions.parse(url, username, password);
        return new ConnectionFactory() {
            @Override
            public Connection connect(Deadline deadline) {
                return PostgresConnection.connect(options, deadline);
            }

            @Override
            public SqlSyntax syntax() {
                return SqlSyntax.POSTGRESQL;
            }
        };
    }
}
