/** Annotation-based controllers, and the server that calls them. */
module dev.todaka.summarloom.web {
    requires transitive dev.todaka.summarloom.context;
    requires transitive dev.todaka.summarloom.http.server;
    requires transitive dev.todaka.summarloom.json;

    exports dev.todaka.summarloom.web;
    exports dev.todaka.summarloom.web.validation;

    opens dev.todaka.summarloom.web to dev.todaka.summarloom.context;

    provides dev.todaka.summarloom.context.AutoConfiguration with
            dev.todaka.summarloom.web.WebAutoConfiguration;
}
