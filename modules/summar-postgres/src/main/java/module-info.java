/** The driver for PostgreSQL. */
module dev.todaka.summarloom.postgres {
    requires transitive dev.todaka.summarloom.sql;

    exports dev.todaka.summarloom.postgres;

    provides dev.todaka.summarloom.sql.Driver with
            dev.todaka.summarloom.postgres.PostgresDriver;
}
