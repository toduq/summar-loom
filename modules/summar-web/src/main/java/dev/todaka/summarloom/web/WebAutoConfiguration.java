package dev.todaka.summarloom.web;

import dev.todaka.summarloom.context.ApplicationContext;
import dev.todaka.summarloom.context.AutoConfiguration;
import dev.todaka.summarloom.context.Bean;
import dev.todaka.summarloom.context.ConditionalOnMissingBean;
import dev.todaka.summarloom.context.ConditionalOnProperty;
import dev.todaka.summarloom.context.Configuration;
import dev.todaka.summarloom.context.Import;
import dev.todaka.summarloom.context.ObjectProvider;
import dev.todaka.summarloom.context.Order;
import dev.todaka.summarloom.context.Value;
import dev.todaka.summarloom.json.JsonMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Starts a web server in every application that uses this module. */
@Configuration(proxyBeanMethods = false)
@Import({ServerProperties.class, SessionProperties.class, CsrfProperties.class})
public class WebAutoConfiguration implements AutoConfiguration {

    @Override
    public List<Class<?>> configurations() {
        return List.of(WebAutoConfiguration.class);
    }

    @Bean
    @ConditionalOnMissingBean
    JsonMapper jsonMapper() {
        return new JsonMapper();
    }

    @Bean
    @ConditionalOnMissingBean
    SessionRepository sessionRepository(SessionProperties properties) {
        return new MemorySessionRepository(properties.maxSessions(), System::nanoTime);
    }

    /** Filters with a negative order run before it, and therefore also for the requests it rejects. */
    @Bean
    @Order(0)
    @ConditionalOnProperty(value = "server.csrf.enabled", matchIfMissing = true)
    Filter csrfFilter(CsrfProperties properties) {
        return new CsrfFilter(properties.trustedOrigins());
    }

    @Bean
    WebServer webServer(ServerProperties properties, ApplicationContext context, JsonMapper json,
            SessionProperties sessionProperties, SessionRepository sessionRepository,
            ObjectProvider<Filter> filters, ObjectProvider<WebMvcConfigurer> configurers,
            @Value("${summar.lifecycle.timeout-per-shutdown-phase:30s}") Duration shutdownTimeout) {
        // Collects the controllers when the server starts, after all beans have been created
        return new WebServer(properties, shutdownTimeout, () -> {
            var interceptors = new InterceptorRegistry();
            var resolvers = new ArrayList<HandlerMethodArgumentResolver>();
            configurers.orderedStream().forEach(configurer -> {
                configurer.addInterceptors(interceptors);
                configurer.addArgumentResolvers(resolvers);
            });
            boolean includeMessage = properties.error() != null
                    && properties.error().includeMessage() == ServerProperties.Error.IncludeMessage.ALWAYS;
            return new DispatcherHandler(new ControllerMappings(context, json, resolvers),
                    filters.orderedStream().toList(), interceptors, json,
                    new RequestSession.Settings(sessionRepository, sessionProperties, json), includeMessage);
        });
    }
}
