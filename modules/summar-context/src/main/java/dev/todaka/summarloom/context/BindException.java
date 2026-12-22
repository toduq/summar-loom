package dev.todaka.summarloom.context;

/** A property cannot be bound to a Java object. */
public class BindException extends RuntimeException {

    private final String property;

    BindException(String property, String message, Throwable cause) {
        super("Cannot bind '" + property + "': " + message, cause);
        this.property = property;
    }

    /** Returns the name of the property that caused the failure. */
    public String getProperty() {
        return property;
    }
}
