package com.example.todo;

import dev.todaka.summarloom.web.validation.NotBlank;
import dev.todaka.summarloom.web.validation.Size;

public record TodoRequest(@NotBlank @Size(max = 100) String title, boolean done) {
}
