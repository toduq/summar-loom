package com.example.todo;

import dev.todaka.summarloom.http.HttpStatus;
import dev.todaka.summarloom.http.ResponseEntity;
import dev.todaka.summarloom.web.DeleteMapping;
import dev.todaka.summarloom.web.ExceptionHandler;
import dev.todaka.summarloom.web.GetMapping;
import dev.todaka.summarloom.web.PathVariable;
import dev.todaka.summarloom.web.PostMapping;
import dev.todaka.summarloom.web.PutMapping;
import dev.todaka.summarloom.web.RequestBody;
import dev.todaka.summarloom.web.RequestMapping;
import dev.todaka.summarloom.web.ResponseStatus;
import dev.todaka.summarloom.web.RestController;
import dev.todaka.summarloom.web.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/todos")
public class TodoController {

    private final TodoService service;

    public TodoController(TodoService service) {
        this.service = service;
    }

    @GetMapping
    public List<Todo> list() {
        return service.findAll();
    }

    @GetMapping("/{id}")
    public Todo get(@PathVariable long id) {
        return service.find(id);
    }

    @PostMapping
    public ResponseEntity<Todo> create(@Valid @RequestBody TodoRequest request) {
        Todo todo = service.create(request);
        return ResponseEntity.created(URI.create("/todos/" + todo.id())).body(todo);
    }

    @PutMapping("/{id}")
    public Todo update(@PathVariable long id, @Valid @RequestBody TodoRequest request) {
        return service.update(id, request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long id) {
        service.delete(id);
    }

    @ExceptionHandler
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public Map<String, String> notFound(TodoNotFoundException e) {
        return Map.of("message", e.getMessage());
    }
}
