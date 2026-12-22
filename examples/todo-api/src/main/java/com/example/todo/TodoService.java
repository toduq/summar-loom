package com.example.todo;

import dev.todaka.summarloom.context.Service;
import dev.todaka.summarloom.http.HttpStatus;
import dev.todaka.summarloom.logging.Logger;
import dev.todaka.summarloom.logging.LoggerFactory;
import dev.todaka.summarloom.web.ResponseStatusException;
import java.util.List;
import java.util.TreeMap;

/** Keeps the items in memory, so that the example runs without a database. */
@Service
public class TodoService {

    private static final Logger log = LoggerFactory.getLogger(TodoService.class);

    private final TodoProperties properties;
    private final TreeMap<Long, Todo> todos = new TreeMap<>();
    private long lastId;

    public TodoService(TodoProperties properties) {
        this.properties = properties;
    }

    public synchronized List<Todo> findAll() {
        return List.copyOf(todos.values());
    }

    public synchronized Todo find(long id) {
        Todo todo = todos.get(id);
        if (todo == null) {
            throw new TodoNotFoundException(id);
        }
        return todo;
    }

    public synchronized Todo create(TodoRequest request) {
        if (todos.size() >= properties.maxItems()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Too many items");
        }
        var todo = new Todo(++lastId, request.title(), request.done());
        todos.put(todo.id(), todo);
        log.atInfo().addKeyValue("todoId", todo.id()).log("Todo created");
        log.debug(() -> "Now there are " + todos.size() + " items");
        return todo;
    }

    public synchronized Todo update(long id, TodoRequest request) {
        find(id);
        var todo = new Todo(id, request.title(), request.done());
        todos.put(id, todo);
        return todo;
    }

    public synchronized void delete(long id) {
        find(id);
        todos.remove(id);
    }
}
