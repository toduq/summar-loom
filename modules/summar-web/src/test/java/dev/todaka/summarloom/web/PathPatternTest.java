package dev.todaka.summarloom.web;

import static org.junit.jupiter.api.Assertions.*;

import dev.todaka.summarloom.http.HttpProtocolException;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class PathPatternTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "/                    | /            | {}",
        "/users               | /users       | {}",
        "/users               | /users/      | ",
        "/users               | /Users       | ",
        "/users/{id}          | /users/a%20b | {id=a b}",
        "/users/{id}          | /users/      | ",
        "/users/{id:[0-9]{2}} | /users/12    | {id=12}",
        "/users/{id:[0-9]{2}} | /users/123   | ",
        "/files/{name}.{ext}  | /files/a.b.c | {ext=c, name=a.b}",
        "/files/*.txt         | /files/a.txt | {}",
        "/files/*.txt         | /files/atxt  | ",
        "/a/*/c               | /a/b/c       | {}",
        "/a/*/c               | /a/b/b/c     | ",
        "/a/**                | /a           | {}",
        "/a/**                | /a/b/c       | {}",
        "/a/**                | /ab          | ",
        "/a/{*rest}           | /a/b/c       | {rest=/b/c}",
    })
    void matches(String pattern, String path, String expected) throws Exception {
        Map<String, String> variables = PathPattern.parse(pattern).match(PathPattern.split(path));
        assertEquals(expected, variables == null ? null : new java.util.TreeMap<>(variables).toString());
    }

    @Test
    void sortsSpecificPatternsFirst() {
        var sorted = Stream.of("/**", "/a/**", "/{x}", "/a/{x}", "/a/*", "/a/b", "/a/{x:b+}", "/a/{x}/c")
                .map(PathPattern::parse).sorted().map(PathPattern::toString).toList();
        assertEquals(List.of("/a/b", "/a/{x:b+}", "/a/{x}/c", "/a/{x}", "/a/*", "/a/**", "/{x}", "/**"), sorted);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/a/../b", "/a/%2e%2e/b", "/./a", "/a%2fb", "/a%5cb", "/a%00", "/a%0ab", "/%zz"})
    void rejectsPathsThatOthersMayReadDifferently(String path) {
        assertThrows(HttpProtocolException.class, () -> PathPattern.split(path));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/{a", "/{a}/{a}", "/**/a", "/{}"})
    void rejectsInvalidPatterns(String pattern) {
        assertThrows(IllegalArgumentException.class, () -> PathPattern.parse(pattern));
    }
}
