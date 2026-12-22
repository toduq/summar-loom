package dev.todaka.summarloom.sql;

/**
 * Connects to one kind of database. Implementations are found with {@link java.util.ServiceLoader}.
 */
public interface Driver {

    /** Tells whether the driver understands the URL, such as {@code jdbc:mysql://localhost/test}. */
    boolean acceptsUrl(String url);

    /**
     * Prepares to connect, without connecting yet.
     *
     * @param username the user, or null
     * @param password the password, or null
     * @throws IllegalArgumentException if the URL is invalid. The message never contains the password
     */
    ConnectionFactory configure(String url, String username, String password);
}
