package dev.todaka.summarloom.web;

import static org.junit.jupiter.api.Assertions.*;

import dev.todaka.summarloom.web.validation.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ValidatorTest {

    record Item(@NotBlank String name, @Positive BigDecimal price) {}

    record Order(@NotNull Long id, @Size(min = 1, max = 2) @Valid List<Item> items, @Email String email,
            @Min(1) @Max(5) int priority, @Pattern(regexp = "[A-Z]+") Optional<String> code, @Valid Item extra) {}

    @Test
    void acceptsValidObjectsAndNulls() {
        var item = new Item("a", BigDecimal.ONE);
        assertEquals(List.of(), Validator.validate(
                new Order(1L, List.of(item), "a.b+c@example.co.jp", 5, Optional.of("AB"), item)));
        assertEquals(List.of(), Validator.validate(new Order(1L, null, null, 1, Optional.empty(), null)));
    }

    @Test
    void reportsPathsAndMessages() {
        var violations = Validator.validate(new Order(null,
                List.of(new Item("a", null), new Item(" ", BigDecimal.ZERO), new Item("b", null)),
                "a@b@c", 6, Optional.of("x"), null));
        assertEquals(List.of(
                new ConstraintViolation("id", "must not be null"),
                new ConstraintViolation("items", "size must be between 1 and 2"),
                new ConstraintViolation("items[1].name", "must not be blank"),
                new ConstraintViolation("items[1].price", "must be greater than 0"),
                new ConstraintViolation("email", "must be a well-formed email address"),
                new ConstraintViolation("priority", "must be less than or equal to 5"),
                new ConstraintViolation("code", "must match \"[A-Z]+\"")), violations);
    }
}
