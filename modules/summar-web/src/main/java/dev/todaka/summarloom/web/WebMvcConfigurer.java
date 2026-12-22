package dev.todaka.summarloom.web;

import java.util.List;

/** Implemented by beans that customize the handling of requests. */
public interface WebMvcConfigurer {

    default void addInterceptors(InterceptorRegistry registry) {
    }

    /** Adds resolvers to the list. The first one that supports a parameter supplies its value. */
    default void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
    }
}
