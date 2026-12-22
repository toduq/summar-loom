package dev.todaka.summarloom.mysql;

import dev.todaka.summarloom.core.Deadline;
import dev.todaka.summarloom.sql.Connection;
import dev.todaka.summarloom.sql.ConnectionFactory;
import dev.todaka.summarloom.sql.Driver;
import dev.todaka.summarloom.sql.SqlSyntax;

/** Connects to MySQL with URLs such as {@code jdbc:mysql://localhost:3306/test}. */
public final class MySqlDriver implements Driver {

    @Override
    public boolean acceptsUrl(String url) {
        return MySqlOptions.acceptsUrl(url);
    }

    @Override
    public ConnectionFactory configure(String url, String username, String password) {
        MySqlOptions options = MySqlOptions.parse(url, username, password);
        return new ConnectionFactory() {
            @Override
            public Connection connect(Deadline deadline) {
                return MySqlConnection.connect(options, deadline);
            }

            @Override
            public SqlSyntax syntax() {
                return SqlSyntax.MYSQL;
            }
        };
    }
}
