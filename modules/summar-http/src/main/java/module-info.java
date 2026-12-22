/** HTTP types and the wire format shared by the server and the client. */
@SuppressWarnings("module") // The modules named in "to" are compiled after this one
module dev.todaka.summarloom.http {
    requires transitive dev.todaka.summarloom.core;

    exports dev.todaka.summarloom.http;
    exports dev.todaka.summarloom.http.codec to
            dev.todaka.summarloom.http.server,
            dev.todaka.summarloom.web;
}
