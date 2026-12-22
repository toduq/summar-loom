package dev.todaka.summarloom.context;

/** Several beans match the requested type, and none of them is preferred. */
public class NoUniqueBeanDefinitionException extends NoSuchBeanDefinitionException {

    public NoUniqueBeanDefinitionException(String message) {
        super(message);
    }
}
