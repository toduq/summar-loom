/** Dependency injection, configuration, and application startup. */
module dev.todaka.summarloom.context {
    requires transitive dev.todaka.summarloom.core;
    requires transitive dev.todaka.summarloom.logging;

    exports dev.todaka.summarloom.context;

    uses dev.todaka.summarloom.context.AutoConfiguration;
}
