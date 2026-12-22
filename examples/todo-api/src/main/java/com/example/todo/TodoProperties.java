package com.example.todo;

import dev.todaka.summarloom.context.ConfigurationProperties;
import dev.todaka.summarloom.context.DefaultValue;

@ConfigurationProperties("todo")
public record TodoProperties(@DefaultValue("1000") int maxItems) {
}
