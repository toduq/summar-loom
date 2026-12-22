package com.example.todo;

import dev.todaka.summarloom.context.SummarApplication;
import dev.todaka.summarloom.context.SummarBootApplication;

@SummarBootApplication
public class TodoApplication {

    public static void main(String[] args) {
        SummarApplication.run(TodoApplication.class, args);
    }
}
