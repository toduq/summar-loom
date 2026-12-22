package dev.todaka.summarloom.web;

/** Implemented by beans that customize the handling of requests. */
public interface WebMvcConfigurer {

    default void addInterceptors(InterceptorRegistry registry) {
    }
}
