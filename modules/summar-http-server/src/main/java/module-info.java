/** An HTTP/1.1 server that handles every connection on its own virtual thread. */
module dev.todaka.summarloom.http.server {
    requires dev.todaka.summarloom.logging;
    requires transitive dev.todaka.summarloom.http;

    exports dev.todaka.summarloom.http.server;
}
