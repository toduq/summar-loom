package dev.todaka.summarloom.context;

import java.lang.annotation.Annotation;
import java.util.List;
import java.util.Map;

/** The container that holds the beans of an application. */
public interface ApplicationContext extends ApplicationEventPublisher, AutoCloseable {

    <T> T getBean(Class<T> type);

    <T> T getBean(String name, Class<T> type);

    /** Returns the beans of the type by name, in order. */
    <T> Map<String, T> getBeansOfType(Class<T> type);

    /** Returns the names of the beans whose class has the annotation, directly or as a meta-annotation. */
    List<String> getBeanNamesForAnnotation(Class<? extends Annotation> annotation);

    /** Returns the class of a bean, without the subclass that the container may have generated. */
    Class<?> getType(String name);

    boolean containsBean(String name);

    Environment getEnvironment();

    /** Stops the application and destroys the beans. Has no effect the second time. */
    @Override
    void close();
}
