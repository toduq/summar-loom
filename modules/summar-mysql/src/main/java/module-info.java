/** The driver for MySQL. */
module dev.todaka.summarloom.mysql {
    requires transitive dev.todaka.summarloom.sql;

    exports dev.todaka.summarloom.mysql;

    provides dev.todaka.summarloom.sql.Driver with
            dev.todaka.summarloom.mysql.MySqlDriver;
}
