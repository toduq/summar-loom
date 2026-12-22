package dev.todaka.summarloom.web;

import dev.todaka.summarloom.http.HttpStatus;
import dev.todaka.summarloom.web.validation.ConstraintViolation;
import java.util.List;

/** A parameter violates its constraints. */
public final class HandlerMethodValidationException extends RequestException {

    private final List<ConstraintViolation> violations;

    HandlerMethodValidationException(List<ConstraintViolation> violations) {
        super(HttpStatus.BAD_REQUEST, "Validation failed: " + violations, null);
        this.violations = violations;
    }

    /** Returns the violations. Their paths are the names of the parameters. */
    public List<ConstraintViolation> getViolations() {
        return violations;
    }
}
