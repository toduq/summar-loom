package dev.todaka.summarloom.web.sample;

import dev.todaka.summarloom.context.*;
import dev.todaka.summarloom.http.*;
import dev.todaka.summarloom.http.server.*;
import dev.todaka.summarloom.logging.MDC;
import dev.todaka.summarloom.web.*;
import dev.todaka.summarloom.web.validation.*;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.reflect.Parameter;
import java.net.URI;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@SummarBootApplication
public class WebApplication {

    enum Color { RED, DARK_BLUE }

    record User(long id, @NotBlank String name) {}

    record Search(String q, int page, List<String> tags) {}

    @Retention(RetentionPolicy.RUNTIME)
    @interface CurrentUser {}

    static class NotFound extends RuntimeException {
        NotFound(String message) {
            super(message);
        }
    }

    @ResponseStatus(HttpStatus.CONFLICT)
    static class Conflict extends RuntimeException {}

    @RestController
    @RequestMapping("/users")
    static class UserController {

        @GetMapping
        List<User> list(@RequestParam(defaultValue = "1") @Min(1) int page, @RequestParam Optional<String> q) {
            return List.of(new User(page, q.orElse("none")));
        }

        @GetMapping("/{id}")
        User get(@PathVariable long id) {
            if (id == 0) {
                throw new NotFound("user 0");
            }
            return new User(id, "user");
        }

        @GetMapping("/me")
        User me(@RequestHeader("X-Name") String name, @CookieValue(name = "session", required = false) String session) {
            return new User(0, name + "/" + session);
        }

        @PostMapping
        ResponseEntity<User> create(@Valid @RequestBody User user) {
            return ResponseEntity.created(URI.create("/users/" + user.id())).body(user);
        }

        @DeleteMapping("/{id}")
        @ResponseStatus(HttpStatus.NO_CONTENT)
        void delete(@PathVariable long id) {
        }

        @ExceptionHandler
        ResponseEntity<Map<String, String>> notFound(NotFound e) {
            return ResponseEntity.status(404).body(Map.of("missing", e.getMessage()));
        }
    }

    @RestController
    static class MiscController {

        @GetMapping("/text")
        String text() {
            return "<b>日本</b>";
        }

        @GetMapping(path = "/html", produces = MediaType.TEXT_HTML_VALUE)
        String html() {
            return "<b>x</b>";
        }

        @GetMapping("/bytes")
        byte[] bytes() {
            return new byte[] {1, 2};
        }

        @GetMapping("/stream")
        StreamingResponseBody stream() {
            return output -> {
                for (int i = 0; i < 10_000; i++) {
                    output.write("line\n".getBytes());
                }
            };
        }

        @GetMapping("/convert")
        String convert(Color color, @RequestParam LocalDate date, @RequestParam List<Integer> ids, Integer missing) {
            return color + " " + date + " " + ids + " " + missing;
        }

        @RequestMapping(path = "/search", method = {HttpMethod.GET, HttpMethod.POST})
        Search search(Search search) {
            return search;
        }

        @PostMapping(path = "/upper", consumes = MediaType.TEXT_PLAIN_VALUE)
        String upper(@RequestBody String body) {
            return body.toUpperCase(java.util.Locale.ROOT);
        }

        @GetMapping("/raw")
        void raw(HttpServerRequest request, HttpServerResponse response) throws Exception {
            response.setHeader("X-Agent", String.valueOf(request.getAttribute("filtered")));
            response.getOutputStream().write("raw".getBytes());
        }

        @GetMapping("/current-user")
        String currentUser(@CurrentUser User user, @CurrentUser @Max(9) long id, String name) {
            return user + " " + id + " " + name;
        }

        @GetMapping("/attributes")
        String attributes(@RequestAttribute String filtered, @RequestAttribute(required = false) String missing,
                @RequestAttribute("missing") Optional<String> optional) {
            return filtered + " " + missing + " " + optional;
        }

        @GetMapping("/missing-attribute")
        String missingAttribute(@RequestAttribute String missing) {
            return missing;
        }

        @GetMapping("/log-context")
        String logContext() {
            return MDC.getCopyOfContextMap().toString();
        }

        @GetMapping("/fail-late")
        void failLate(HttpServerResponse response) throws Exception {
            response.getOutputStream().write(new byte[100_000]);
            response.getOutputStream().flush();
            throw new IllegalStateException("late");
        }

        @GetMapping("/fail-with-headers")
        void failWithHeaders(HttpServerResponse response) throws Exception {
            response.setHeader("X-Controller", "partial");
            response.setHeader("X-Filter", "overwritten");
            response.getHeaders().setContentLength(1000);
            response.getOutputStream().write("partial".getBytes());
            throw new IllegalStateException("failed");
        }

        @GetMapping("/fail/{kind}")
        String fail(@PathVariable String kind) throws Exception {
            throw switch (kind) {
                case "conflict" -> new Conflict();
                case "status" -> new ResponseStatusException(HttpStatus.GONE, "it is gone");
                case "advice" -> new IllegalArgumentException("cause", new java.io.IOException("io"));
                default -> new IllegalStateException("internal details");
            };
        }
    }

    @RestControllerAdvice
    static class Advice {
        @ExceptionHandler(java.io.IOException.class)
        @ResponseStatus(HttpStatus.BAD_GATEWAY)
        Map<String, String> handle(java.io.IOException e) {
            return Map.of("handled", e.getMessage());
        }

        @ExceptionHandler
        @ResponseStatus(HttpStatus.BAD_REQUEST)
        List<ConstraintViolation> invalid(MethodArgumentNotValidException e) {
            return e.getFieldErrors();
        }
    }

    @Component
    @Order(-1)
    static class AttributeFilter implements Filter {
        @Override
        public void doFilter(HttpServerRequest request, HttpServerResponse response, FilterChain chain)
                throws Exception {
            response.setHeader("X-Filter", "yes");
            response.addCookie(ResponseCookie.from("a", "1").build());
            response.addCookie(ResponseCookie.from("b", "2").build());
            response.getHeaders().setContentLength(1000);
            if ("no".equals(request.getHeader("X-Allowed"))) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            }
            request.setAttribute("filtered", "yes");
            response.getHeaders().remove(HttpHeaders.CONTENT_LENGTH);
            chain.doFilter(request, response);
            if ("late".equals(request.getHeader("X-Allowed"))) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            }
        }
    }

    @RestController
    @RequestMapping("/session")
    static class SessionController {

        record Login(User user, java.time.Instant time) {}

        @GetMapping
        String get(HttpServerRequest request) {
            HttpSession session = HttpSession.getSession(request, false);
            if (session == null) {
                return "none";
            }
            Login login = session.getAttribute("login", Login.class);
            return login == null ? "anonymous" : login.user().name();
        }

        @PostMapping("/visit")
        String visit(HttpSession session) {
            Integer visits = session.getAttribute("visits", Integer.class);
            session.setAttribute("visits", visits == null ? 1 : visits + 1);
            return session.getAttribute("visits", int.class) + " " + session.getId();
        }

        @PostMapping("/login")
        void login(HttpSession session, @RequestParam(defaultValue = "false") boolean fail) {
            session.changeSessionId();
            session.setAttribute("login", new Login(new User(1, "alice"), java.time.Instant.EPOCH));
            if (fail) {
                throw new IllegalStateException("after the login");
            }
        }

        @PostMapping("/logout")
        String logout(HttpSession session) {
            session.invalidate();
            try {
                session.setAttribute("login", "x");
                return "still usable";
            } catch (IllegalStateException e) {
                return e.getMessage();
            }
        }

        @PostMapping("/restart")
        void restart(HttpSession session, HttpServerRequest request) {
            session.invalidate();
            HttpSession.getSession(request).setAttribute("visits", 100);
        }

        @PostMapping("/late")
        void late(HttpServerRequest request, HttpServerResponse response) throws Exception {
            response.getOutputStream().flush();
            HttpSession.getSession(request);
        }
    }

    @Configuration
    static class WebConfig implements WebMvcConfigurer {
        @Override
        public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
            resolvers.add(new HandlerMethodArgumentResolver() {
                @Override
                public boolean supportsParameter(Parameter parameter) {
                    return parameter.isAnnotationPresent(CurrentUser.class);
                }

                @Override
                public Object resolveArgument(Parameter parameter, HttpServerRequest request) {
                    String id = request.getHeader("X-User-Id");
                    if (id == null) {
                        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
                    }
                    return parameter.getType() == long.class ? (Object) Long.valueOf(id)
                            : new User(Long.parseLong(id), "current");
                }
            });
        }

        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            registry.addInterceptor(new HandlerInterceptor() {
                @Override
                public boolean preHandle(HttpServerRequest request, HttpServerResponse response, HandlerMethod handler) {
                    response.setHeader("X-Handler", handler.method().getName());
                    return true;
                }
            }).addPathPatterns("/users/**").excludePathPatterns("/users/me");
            registry.addInterceptor(new HandlerInterceptor() {
                @Override
                public boolean preHandle(HttpServerRequest request, HttpServerResponse response, HandlerMethod handler) {
                    // Not removed, because the server does that
                    MDC.put("requestId", request.getHeader("X-Request-Id"));
                    return true;
                }
            }).addPathPatterns("/**");
        }
    }
}
