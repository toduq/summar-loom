package dev.todaka.summarloom.redis;

import dev.todaka.summarloom.context.AutoConfiguration;
import dev.todaka.summarloom.context.Bean;
import dev.todaka.summarloom.context.ConditionalOnMissingBean;
import dev.todaka.summarloom.context.Configuration;
import dev.todaka.summarloom.context.Import;
import java.util.List;

/** Provides access to Redis in every application that uses this module. */
@Configuration(proxyBeanMethods = false)
@Import(RedisProperties.class)
public class RedisAutoConfiguration implements AutoConfiguration {

    @Override
    public List<Class<?>> configurations() {
        return List.of(RedisAutoConfiguration.class);
    }

    @Bean
    @ConditionalOnMissingBean
    RedisConnectionFactory redisConnectionFactory(RedisProperties properties) {
        return new RedisConnectionFactory(properties);
    }

    @Bean
    @ConditionalOnMissingBean
    StringRedisTemplate stringRedisTemplate(RedisConnectionFactory factory) {
        return new StringRedisTemplate(factory);
    }
}
