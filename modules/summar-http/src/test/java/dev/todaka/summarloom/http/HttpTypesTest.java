package dev.todaka.summarloom.http;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class HttpTypesTest {

    @Test
    void headersRejectInjection() {
        var headers = new HttpHeaders();
        assertThrows(IllegalArgumentException.class, () -> headers.set("X", "a\r\nSet-Cookie: b=c"));
        assertThrows(IllegalArgumentException.class, () -> headers.set("X: y", "a"));
        assertThrows(IllegalArgumentException.class, () -> headers.set("X", "日本"));
        headers.add("content-type", "text/plain");
        assertEquals(MediaType.TEXT_PLAIN, headers.getContentType());
    }

    @Test
    void mediaTypes() {
        var type = MediaType.parseMediaType("Text/HTML; charset=\"utf-8\"; a=\"x;\\\"y\"");
        assertEquals("text", type.type());
        assertEquals("x;\"y", type.parameters().get("a"));
        assertEquals(type, MediaType.parseMediaType(type.toString()));
        assertTrue(MediaType.parseMediaType("text/*").includes(type));
        assertFalse(type.includes(MediaType.ALL));
        assertTrue(MediaType.parseMediaType("application/problem+json").isJson());
        assertEquals("a/b;q=0.9,text/html;q=0.5,text/*;q=0.5,*/*;q=0.5", MediaType
                .parseAccept("*/*;q=0.5, text/*;q=0.5, x/y;q=0, text/html;q=0.5, a/b;q=0.9").stream()
                .map(MediaType::toString).collect(Collectors.joining(",")));
        for (String bad : List.of("", "text", "text/", "a/b/c", "a b/c", "a/b;c")) {
            assertThrows(IllegalArgumentException.class, () -> MediaType.parseMediaType(bad), bad);
        }
    }

    @Test
    void cookies() {
        assertEquals("a=b; Path=/; Max-Age=60; Secure; HttpOnly; SameSite=Lax", ResponseCookie.from("a", "b")
                .path("/").maxAge(Duration.ofMinutes(1)).secure(true).httpOnly(true).sameSite("Lax").build().toString());
        assertThrows(IllegalArgumentException.class, () -> ResponseCookie.from("a", "b;c"));
    }

    @Test
    void statusCodes() {
        assertSame(HttpStatus.NOT_FOUND, HttpStatusCode.valueOf(404));
        assertTrue(HttpStatusCode.valueOf(499).is4xxClientError());
        assertThrows(IllegalArgumentException.class, () -> HttpStatusCode.valueOf(42));
    }
}
