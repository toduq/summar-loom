package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.HttpStatus;
import dev.todaka.summarloom.web.validation.ConstraintViolation;
import java.util.List;

/** An object marked with {@link dev.todaka.summarloom.web.validation.Valid} is not valid. */
public final class MethodArgumentNotValidException extends RequestException {

    private final List<ConstraintViolation> violations;

    MethodArgumentNotValidException(List<ConstraintViolation> violations) {
        super(HttpStatus.BAD_REQUEST, "Validation failed: " + violations, null);
        this.violations = violations;
    }

    /** Returns the violations. Their paths are relative to the validated object. */
    public List<ConstraintViolation> getFieldErrors() {
        return violations;
    }
}
