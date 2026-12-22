package dev.todaka.summarloom.context;

/** No bean matches the requested type or name. */
public class NoSuchBeanDefinitionException extends BeansException {

    public NoSuchBeanDefinitionException(String message) {
        super(message);
    }
}
