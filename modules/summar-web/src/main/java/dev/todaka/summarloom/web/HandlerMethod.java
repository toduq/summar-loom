package dev.todaka.summarloom.web;

import java.lang.annotation.Annotation;
import java.lang.reflect.Method;

/** The controller method selected for a request. */
public record HandlerMethod(Object bean, Method method) {

    /** Returns the annotation of the method, or null. */
    public <A extends Annotation> A getMethodAnnotation(Class<A> type) {
        return method.getAnnotation(type);
    }
}
