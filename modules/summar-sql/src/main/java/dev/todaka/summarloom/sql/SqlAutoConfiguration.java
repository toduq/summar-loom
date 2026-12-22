package dev.todaka.summarloom.sql;

import dev.todaka.summarloom.context.AutoConfiguration;
import dev.todaka.summarloom.context.Bean;
import dev.todaka.summarloom.context.ConditionalOnMissingBean;
import dev.todaka.summarloom.context.Configuration;
import dev.todaka.summarloom.context.Environment;
import dev.todaka.summarloom.context.Import;
import dev.todaka.summarloom.context.MethodInterceptor;
import dev.todaka.summarloom.context.ObjectProvider;
import java.time.Duration;
import java.util.List;

/** Provides access to the database in every application that uses this module. */
@Configuration(proxyBeanMethods = false)
@Import(DataSourceProperties.class)
public class SqlAutoConfiguration implements AutoConfiguration {

    @Override
    public List<Class<?>> configurations() {
        return List.of(SqlAutoConfiguration.class);
    }

    @Bean
    @ConditionalOnMissingBean
    DataSource dataSource(DataSourceProperties properties) {
        if (properties.url() == null) {
            throw new IllegalStateException("Set summar.datasource.url, or define a DataSource bean");
        }
        return PooledDataSource.create(properties.url(), properties.username(), properties.password(),
                properties.pool() == null ? PooledDataSource.Settings.DEFAULT : properties.pool());
    }

    @Bean
    @ConditionalOnMissingBean
    JdbcTemplate jdbcTemplate(DataSource dataSource, Environment environment) {
        return new JdbcTemplate(dataSource,
                environment.getProperty("summar.jdbc.template.query-timeout", Duration.class));
    }

    @Bean
    @ConditionalOnMissingBean
    JdbcClient jdbcClient(JdbcTemplate template) {
        return JdbcClient.create(template);
    }

    @Bean
    @ConditionalOnMissingBean
    TransactionManager transactionManager(DataSource dataSource) {
        return new TransactionManager(dataSource);
    }

    @Bean
    @ConditionalOnMissingBean
    TransactionTemplate transactionTemplate(TransactionManager manager) {
        return new TransactionTemplate(manager);
    }

    @Bean
    MethodInterceptor transactionInterceptor(ObjectProvider<TransactionManager> manager) {
        return new TransactionInterceptor(manager);
    }
}
