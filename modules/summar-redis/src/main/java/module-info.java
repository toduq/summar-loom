/** Access to Redis, either a single server or a cluster. */
module dev.todaka.summarloom.redis {
    requires transitive dev.todaka.summarloom.context;
    requires transitive dev.todaka.summarloom.json;

    exports dev.todaka.summarloom.redis;

    opens dev.todaka.summarloom.redis to dev.todaka.summarloom.context;

    provides dev.todaka.summarloom.context.AutoConfiguration with
            dev.todaka.summarloom.redis.RedisAutoConfiguration;
}
