package dev.todaka.summarloom.sql;

import dev.todaka.summarloom.core.Deadline;

/** Opens connections to a certain database. */
public interface ConnectionFactory {

    /**
     * Opens a connection.
     *
     * @throws DataAccessException if this is not possible by the deadline
     */
    Connection connect(Deadline deadline);

    SqlSyntax syntax();
}
