package dev.todaka.summarloom.web.validation;

/**
 * A value that breaks a constraint.
 *
 * @param field the path to the value, such as {@code "items[0].name"}
 */
public record ConstraintViolation(String field, String message) {
}
