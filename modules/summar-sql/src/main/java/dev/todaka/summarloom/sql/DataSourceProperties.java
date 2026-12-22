package dev.todaka.summarloom.sql;

import dev.todaka.summarloom.context.ConfigurationProperties;

/**
 * The settings of the database.
 *
 * @param url the address, such as {@code jdbc:mysql://localhost:3306/test}
 */
@ConfigurationProperties("summar.datasource")
public record DataSourceProperties(String url, String username, String password, PooledDataSource.Settings pool) {

    @Override
    public String toString() {
        // Both the URL and the password may be confidential
        return "DataSourceProperties[username=" + username + ", pool=" + pool + "]";
    }
}
