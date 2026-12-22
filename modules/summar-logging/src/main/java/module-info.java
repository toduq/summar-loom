/** Structured logging with levels and a diagnostic context. Also receives what is sent to {@link System.Logger}. */
module dev.todaka.summarloom.logging {
    exports dev.todaka.summarloom.logging;

    provides System.LoggerFinder with
            dev.todaka.summarloom.logging.SystemLoggerFinder;
}
