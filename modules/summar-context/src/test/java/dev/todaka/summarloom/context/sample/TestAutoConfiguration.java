package dev.todaka.summarloom.context.sample;

import dev.todaka.summarloom.context.AutoConfiguration;
import dev.todaka.summarloom.context.Bean;
import dev.todaka.summarloom.context.ConditionalOnMissingBean;
import dev.todaka.summarloom.context.Configuration;
import java.util.List;

public class TestAutoConfiguration implements AutoConfiguration {

    public record Clock(String name) {}

    public record Greeting(String text) {}

    @Configuration
    static class Defaults {
        @Bean
        @ConditionalOnMissingBean
        Clock defaultClock() {
            return new Clock("auto");
        }

        @Bean
        @ConditionalOnMissingBean
        Greeting defaultGreeting() {
            return new Greeting("auto");
        }
    }

    @Override
    public List<Class<?>> configurations() {
        return List.of(Defaults.class);
    }
}
