/** Access to SQL databases: connection pool, templates, and transactions. Drivers are separate modules. */
module dev.todaka.summarloom.sql {
    requires transitive dev.todaka.summarloom.context;

    exports dev.todaka.summarloom.sql;

    opens dev.todaka.summarloom.sql to dev.todaka.summarloom.context;

    uses dev.todaka.summarloom.sql.Driver;

    provides dev.todaka.summarloom.context.AutoConfiguration with
            dev.todaka.summarloom.sql.SqlAutoConfiguration;
}
