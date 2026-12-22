# Summar Loom

[![CI](https://github.com/toduq/summar-loom/actions/workflows/ci.yml/badge.svg?branch=master)](https://github.com/toduq/summar-loom/actions/workflows/ci.yml)

**The Spring Boot programming model on nothing but the JDK, built for virtual threads.**

Summar Loom offers the annotations, dependency injection, and configuration that Spring Boot developers know, on top of its own implementation: an HTTP server, a JSON library, an HTTP client, and drivers for PostgreSQL, MySQL, Redis, and Elasticsearch, with zero external runtime dependencies. Concurrency and protocol state transitions are specified in [Quint](https://github.com/quint-co/quint), and the implementation is checked against those verified specifications.

> [!IMPORTANT]
> **This project is at an early stage and not ready for production.** Web applications with JSON APIs, PostgreSQL, MySQL, and Redis already work; the HTTP client and the Elasticsearch client do not exist yet. This README doubles as the design document, and marks what is still planned. Nothing has been published to Maven Central so far.

## Quick start

```java
@SummarBootApplication
public class TodoApplication {
    public static void main(String[] args) {
        SummarApplication.run(TodoApplication.class, args);
    }
}

public record TodoRequest(@NotBlank @Size(max = 100) String title, boolean done) {}

@RestController
@RequestMapping("/todos")
public class TodoController {

    private final TodoService service;

    public TodoController(TodoService service) {
        this.service = service;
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

    @ExceptionHandler
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public Map<String, String> notFound(TodoNotFoundException e) {
        return Map.of("message", e.getMessage());
    }
}
```

The complete application is in [`examples/todo-api`](examples/todo-api). With JDK 25 installed, run it like this:

```sh
./gradlew :examples:todo-api:run
curl -i localhost:8080/todos -H 'Content-Type: application/json' -d '{"title": "Try Summar Loom"}'
```

Applications must be compiled with `-parameters`, because names of parameters are used for injection and binding. In Gradle, add `options.compilerArgs << '-parameters'` to the `JavaCompile` tasks.

## Why

Spring Boot is the de facto standard for web development in Java, but even a small application pulls in a large set of transitive dependencies. Teams end up investigating, upgrading, retesting, and releasing for vulnerabilities in features they never use.

Summar Loom focuses on commonly used features and implements them in a single repository, reducing what you need to keep up to date to **two things: the JDK and Summar Loom**.

### Trade-offs

Removing dependencies does not remove vulnerabilities. We give up the track record of widely used libraries and take on that responsibility ourselves, and CVE scanners will not report flaws nobody has discovered yet. Three rules follow from this:

- **Stay small.** Prefer a codebase that can be read in full over feature completeness.
- **Never implement cryptography.** Use the JDK's JSSE and JCA for TLS, hashing, signatures, and random numbers.
- **Put verification at the center.** Quint, fuzzing, and tests against real servers are mandatory steps.

There is prior art, such as [Helidon](https://helidon.io/), which is built on virtual threads, and [Minum](https://github.com/byronka/minum), which has zero dependencies. Summar Loom differs in owning the stack down to the database drivers and in making formal specifications part of the development process.

## Design principles

| Principle | What it means |
|---|---|
| Zero runtime dependencies | Only JDK modules are used. Even `java.sql` (JDBC) and `java.net.http` are excluded |
| Java 25 or later | No APIs that are in preview in JDK 25. Structured Concurrency stays out of the public API until it is final |
| Blocking I/O only | One task, one virtual thread. No `Future`, callback, or reactive APIs are exposed |
| Familiar to Spring Boot users | The same annotations, dependency injection, and configuration, in our own packages. When a behavior is in doubt, we follow the documented behavior of Spring Boot, simplified where that pays off |
| Mandatory limits and deadlines | Every I/O operation has a deadline; every buffer, queue, and pool has a limit. Nothing is unbounded by default |
| Fail safe | Connections in an uncertain state are discarded, never reused. An unknown outcome is never reported as success or failure |

"Zero dependencies" is a promise about the artifacts users receive. Building and testing use tools such as Gradle, JUnit, Quint, and Docker, but none of them appear as dependencies of the published JARs and metadata.

### Non-goals

- Binary compatibility with Spring, Servlet, or JDBC. The concepts and names match, but the packages differ, and libraries written for those APIs do not work
- Server-side view templates and an ORM (we stop at JSON, SQL, and record mapping)
- Reactive or asynchronous APIs
- Support for Java 24 or earlier
- Custom implementations of TLS or cryptographic algorithms
- HTTP/3 (the JDK has no public QUIC API)

## Programming model

### What works today

| Area | Supported |
|---|---|
| Beans | `@Component`, `@Service`, `@Repository`, `@Configuration`, `@Bean`, `@Import`, component scanning, singleton and prototype `@Scope`, `@Lazy`, `@Order` |
| Injection | Constructors, fields, and methods with `@Autowired`; `@Qualifier`, `@Primary`, `@Value`; generic types, `List<T>`, `Map<String, T>`, `Optional<T>`, `ObjectProvider<T>` |
| Conditions | `@Profile`, `@ConditionalOnProperty`, `@ConditionalOnMissingBean`, auto-configuration by libraries |
| Lifecycle | `@PostConstruct`, `@PreDestroy`, `AutoCloseable` beans, `CommandLineRunner`, `ApplicationRunner`, `@EventListener` |
| Configuration | `application.yml` and `application.properties`, profiles, environment variables, command line arguments, relaxed names, placeholders, `@ConfigurationProperties` for records and JavaBeans |
| Controllers | `@RestController`, `@RequestMapping` and its shortcuts, `@PathVariable`, `@RequestParam`, `@RequestHeader`, `@CookieValue`, `@RequestBody`, `@ModelAttribute`, `@RequestAttribute`, custom parameters with `HandlerMethodArgumentResolver`, `ResponseEntity`, `StreamingResponseBody` |
| Errors | `@ExceptionHandler`, `@RestControllerAdvice`, `@ResponseStatus`, `ResponseStatusException`, the JSON error format of Spring Boot |
| Validation | `@Valid` with `@NotNull`, `@NotBlank`, `@NotEmpty`, `@Size`, `@Min`, `@Max`, `@Positive`, `@PositiveOrZero`, `@Email`, `@Pattern`, also directly on parameters |
| Logging | `Logger` with levels, lazy messages, and attributes; `MDC`; text or JSON output |
| Sessions | `HttpSession` as a parameter or with `HttpSession.getSession(request)`, in memory or in a `SessionRepository` of the application |
| Interception | `Filter` beans, `HandlerInterceptor` through `WebMvcConfigurer`, `MethodInterceptor` for beans |
| SQL | `JdbcClient`, `JdbcTemplate`, `RowMapper`, mapping to records and JavaBeans, streaming, a connection pool, exceptions by cause such as `DuplicateKeyException` |
| Transactions | `@Transactional` with propagation, isolation, timeout, and rollback rules; `TransactionTemplate` |
| Redis | `StringRedisTemplate` and `RedisTemplate` for a single server or a cluster; values, hashes, lists, sets, sorted sets, scripts, transactions, pipelines, Pub/Sub |

### Logging

Loggers are part of every application; there is nothing to add:

```java
private static final Logger log = LoggerFactory.getLogger(OrderService.class);

log.info("Order " + id + " accepted");
log.error("Cannot ship order " + id, exception);
log.debug(() -> "Order: " + describe(order));    // describe is only called if DEBUG is enabled
log.atInfo().addKeyValue("orderId", id).addKeyValue("total", 1200).log("Order accepted");
```

Messages are complete strings, or suppliers for those that are expensive to build. There are no `{}` placeholders. The levels are `TRACE`, `DEBUG`, `INFO`, `WARN`, and `ERROR`.

`MDC` holds attributes of the current thread, which are added to everything it logs:

```java
try (var _ = MDC.putCloseable("orderId", id)) {
    log.info("Payment started");
}
```

Nothing is added automatically. To identify web requests, set the attributes in a `HandlerInterceptor`:

```java
public class RequestIdInterceptor implements HandlerInterceptor {
    @Override
    public boolean preHandle(HttpServerRequest request, HttpServerResponse response, HandlerMethod handler) {
        MDC.put("requestId", UUID.randomUUID().toString());
        MDC.put("requestStartTime", Instant.now().toString());
        return true;
    }
}
```

There is no need to remove them: the server clears the MDC after each request, once failures have been logged. New threads start with an empty one; pass it on with `MDC.getCopyOfContextMap()` and `MDC.setContextMap()`.

The output is text for people by default. For log collectors, choose JSON with one object per line, in which the attributes are separate members:

```yaml
logging:
  level:
    root: info
    com.example.shop: debug
  structured:
    format:
      console: ecs    # or logstash
```

Messages for `System.Logger`, which the JDK and Summar Loom itself use, take the same way. Messages for `java.util.logging` do not.

### Using PostgreSQL and MySQL

Add the module `summar-postgres` or `summar-mysql` and configure the database:

```yaml
summar:
  datasource:
    url: jdbc:postgresql://localhost:5432/shop    # or jdbc:mysql://localhost:3306/shop
    username: shop
    password: ${DB_PASSWORD}
```

```java
@Repository
public class TodoRepository {

    private final JdbcClient jdbcClient;

    public TodoRepository(JdbcClient jdbcClient) {
        this.jdbcClient = jdbcClient;
    }

    public Optional<Todo> find(long id) {
        return jdbcClient.sql("SELECT * FROM todo WHERE id = :id").param("id", id).query(Todo.class).optional();
    }

    @Transactional
    public void complete(List<Long> ids) {
        jdbcClient.sql("UPDATE todo SET done = TRUE WHERE id IN (:ids)").param("ids", ids).update();
        jdbcClient.sql("INSERT INTO audit (message) VALUES (:message)").param("message", "completed " + ids).update();
    }
}
```

`JdbcClient` and `JdbcTemplate` keep their familiar names, and URLs start with `jdbc:postgresql:` or `jdbc:mysql:` as usual, but nothing uses JDBC. The drivers are tested with PostgreSQL 15 and 19 and with MySQL 8.4 and 9.7.

By default, the drivers encrypt connections and verify the certificate and name of the server; servers on the same machine are exempt from the verification. Unknown URL parameters are errors.

- **PostgreSQL:** For a private authority, add `?sslrootcert=/path/to/ca.pem` to the URL. `sslmode` accepts the usual values.
- **MySQL:** For a private authority, add `?trustCertificateKeyStoreType=PEM&trustCertificateKeyStoreUrl=/path/to/ca.pem`. `sslMode` accepts the same values as in Connector/J.

In PostgreSQL, a string can stand for a value of any type, such as `jsonb`, `uuid`, or an enum, and Java arrays work as parameters: `WHERE id = ANY(:ids)`. Write `??` for operators that contain a question mark.

### Using Redis

Add the module `summar-redis`. Configure a single server:

```yaml
summar:
  data:
    redis:
      url: rediss://app:${REDIS_PASSWORD}@redis.example.com:6379    # redis:// does not encrypt
```

or a cluster, of which a few nodes are enough:

```yaml
summar:
  data:
    redis:
      cluster:
        nodes: redis-1.example.com:6379, redis-2.example.com:6379
      password: ${REDIS_PASSWORD}
      ssl:
        enabled: true
```

```java
@Service
public class PageService {

    private final StringRedisTemplate redis;

    public PageService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public long countView(String page) {
        return redis.opsForValue().increment("views:" + page);
    }

    public void cache(String page, String content) {
        redis.opsForValue().set("content:" + page, content, Duration.ofMinutes(10));
    }
}
```

The methods are named as in Spring Data Redis. To store objects as JSON, declare a template with a fixed type, such as `new RedisTemplate<>(factory, RedisSerializer.string(), RedisSerializer.json(User.class))`. A `RedisMessageListenerContainer` receives messages, and connects again when the connection is lost. The client uses RESP3 and is tested with Redis 7.2 and 8.12.

In a cluster:

- Commands go to the master that owns the keys. When slots move or a replica takes over, the client follows and tries again, but only if the command has certainly not run. If the connection is lost while waiting for a reply, you get an exception instead of a possible repetition.
- `delete`, `unlink`, `countExistingKeys`, `multiGet`, and `multiSet` accept keys of different slots and are then not atomic. Everything else that uses several keys, including transactions, needs keys of one slot: give them a common part in braces, such as `{user:1}:name` and `{user:1}:email`.
- Replicas are never read, because their data can be outdated.

### Using sessions

`HttpSession.getSession(request)` returns the session of the client, and creates one if there is none. So does a parameter of the type `HttpSession`:

```java
@PostMapping("/login")
public void login(@Valid @RequestBody Credentials credentials, HttpServerRequest request) {
    Account account = accounts.authenticate(credentials);
    HttpSession session = HttpSession.getSession(request);
    session.changeSessionId();    // A cookie known before the login must not become valid
    session.setAttribute("userId", account.id());
}

@PostMapping("/logout")
public void logout(HttpSession session) {
    session.invalidate();
}
```

A parameter would be created before the method checks the password. Avoid that where anyone can send requests, because failed logins would then fill the memory with sessions.

To protect paths and to pass the user on, combine it with an interceptor and an argument resolver:

```java
@Component
public class LoginConfig implements WebMvcConfigurer {

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new LoginInterceptor()).addPathPatterns("/api/**").excludePathPatterns("/api/login");
    }

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(new CurrentUserResolver());    // Supplies parameters such as @CurrentUser long userId
    }
}

public class LoginInterceptor implements HandlerInterceptor {
    @Override
    public boolean preHandle(HttpServerRequest request, HttpServerResponse response, HandlerMethod handler) {
        HttpSession session = HttpSession.getSession(request, false);
        Long userId = session == null ? null : session.getAttribute("userId", Long.class);
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        request.setAttribute("userId", userId);
        return true;
    }
}
```

Prefer interceptors to filters for this: their patterns are matched against the same decoded path as the controllers, whereas `getRequestURI()` returns the path as sent, in which `/%61pi` is another way to write `/api`.

Sessions are kept in memory and are lost when the application stops. To keep them elsewhere, declare a bean that implements the four methods of `SessionRepository`.

### Requests from other sites

Browsers send cookies even if another site causes the request. Requests other than `GET`, `HEAD`, `OPTIONS`, and `TRACE` are therefore rejected with status 403 if a browser reports, with the headers `Sec-Fetch-Site` or `Origin`, that they come from another site or subdomain. There are no tokens, and clients other than browsers are not affected. Two things remain up to the application:

- `GET` requests must not change anything.
- Other sites that may send requests, such as a frontend on another domain, are listed in `server.csrf.trusted-origins`.

The check is a filter with the order 0. Filters that should also run for rejected requests, such as one that sets security headers, need `@Order` with a negative value.

### Storing passwords

Add the module `summar-security`, and declare the encoder as a bean:

```java
@Bean
PasswordEncoder passwordEncoder() {
    return new Pbkdf2PasswordEncoder();
}
```

```java
String hash = account == null ? null : account.passwordHash();
if (!encoder.matches(password, hash)) {    // null takes as long as a wrong password
    throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
}
if (encoder.upgradeEncoding(hash)) {
    accounts.updateHash(account.id(), encoder.encode(password));
}
```

It uses the PBKDF2 of the JDK with 600,000 iterations. bcrypt, scrypt, and Argon2 are missing because the JDK does not have them. At most half of the processors compute hashes at once, so that logins cannot stop all other requests.

### Settings

| Property | Default | Meaning |
|---|---|---|
| `server.port` | `8080` | Port to listen on; `0` selects a free one |
| `server.address` | all | Address to listen on |
| `server.shutdown` | `graceful` | `immediate` does not wait for requests in progress |
| `summar.lifecycle.timeout-per-shutdown-phase` | `30s` | How long a graceful shutdown waits |
| `server.max-connections` | `8192` | Connections served at once; others wait in the backlog |
| `server.max-http-request-header-size` | `8KB` | Limit for the request line and all headers |
| `server.max-http-request-body-size` | `2MB` | Limit for request bodies |
| `server.connection-timeout` | `20s` | How long to wait for a slow client |
| `server.keep-alive-timeout` | `60s` | How long idle connections are kept |
| `server.session.timeout` | `30m` | How long a session lasts without requests |
| `server.session.max-sessions` | `100000` | Sessions in memory; more are refused with status 503 |
| `server.session.cookie.name` | `SESSION` | Name of the cookie; browsers protect names that start with `__Host-` better, but need TLS |
| `server.session.cookie.secure` | if TLS is used | Set it to `true` behind a proxy that handles TLS |
| `server.session.cookie.same-site` | `lax` | `strict` or `none` |
| `server.session.cookie.max-age` | — | How long browsers keep the cookie after the last request; by default, until they are closed |
| `server.csrf.enabled` | `true` | Whether browser requests from other sites are rejected if they could change something |
| `server.csrf.trusted-origins` | — | Origins that are accepted anyway, such as `https://app.example.com` |
| `server.ssl.key-store`, `server.ssl.key-store-password` | — | Enable HTTPS |
| `server.error.include-message` | `never` | `always` adds exception messages to error responses |
| `summar.profiles.active` | — | Active profiles |
| `logging.level.root`, `logging.level.<name>` | `info` | Level of all loggers, or of a package or class; `off` disables them |
| `logging.structured.format.console` | `text` | `ecs` or `logstash` for JSON |
| `summar.datasource.url`, `.username`, `.password` | — | The database |
| `summar.datasource.pool.maximum-pool-size` | `10` | Open connections at once |
| `summar.datasource.pool.connection-timeout` | `30s` | How long to wait for a connection |
| `summar.datasource.pool.idle-timeout`, `.max-lifetime` | `10m`, `30m` | When to close connections |
| `summar.jdbc.template.query-timeout` | — | Time limit for each statement |
| `summar.data.redis.url` | — | `redis://user:password@host:port/database`, or `rediss://` for TLS |
| `summar.data.redis.host`, `.port`, `.database` | `localhost`, `6379`, `0` | The server, if there is no URL |
| `summar.data.redis.username`, `.password`, `.client-name` | — | Credentials, and a name shown by the server |
| `summar.data.redis.cluster.nodes` | — | Some nodes of a cluster |
| `summar.data.redis.cluster.max-redirects` | `5` | How often to try again while the cluster changes |
| `summar.data.redis.timeout`, `.connect-timeout` | `60s`, `10s` | Limits for each command, and for connecting |
| `summar.data.redis.ssl.enabled` | `false` | Use TLS |
| `summar.data.redis.ssl.ca-certificate` | that of Java | PEM file with trusted authorities |
| `summar.data.redis.ssl.verify-mode` | `full` | `ca` ignores the name of the server; `none` only encrypts |
| `summar.data.redis.pool.max-active`, `.max-wait` | `8`, `30s` | Connections for each server, and how long to wait for one |

### Differences from Spring Boot

These simplifications are deliberate:

- Annotations live in `dev.todaka.summarloom.*`. Properties that start with `spring.` start with `summar.` instead.
- Circular dependencies are always an error.
- YAML is limited to what configuration files need. Anchors, tags, and flow maps are rejected with an error instead of being misread.
- Request bodies have a size limit by default, and paths containing encoded slashes or `..` are rejected.
- A returned `String` is sent as `text/plain` unless `produces` says otherwise, whatever the client accepts.
- In error responses, headers set by filters and interceptors are kept. Those set by the controller that failed are dropped.
- Protection against forged requests is active without a security library, and uses headers of the browser instead of tokens.
- Attributes of sessions are stored as JSON as soon as they are set. `getAttribute` needs the type and returns a copy, and `getId` returns a hash of the cookie. Sessions are not available as `request.getSession()`, because the HTTP server does not know them.
- A `HandlerMethodArgumentResolver` receives the `java.lang.reflect.Parameter`. It is asked before a parameter is bound to the request, so that clients cannot supply its value.
- JSON numbers with a fraction are not silently truncated to integers.
- There is no view rendering, so `@Controller` methods need `@ResponseBody` or `ResponseEntity`.
- `@Transactional` also applies when a method is called by another one of the same object. If it cannot take effect, for example on a private method or a bean created by a `@Bean` method, the application does not start.
- Log messages go to the standard output only. There are no files, appenders, or patterns; leave storing and rotating to the environment.
- If the name of a log attribute is taken by the JSON format, such as `message`, an underscore is appended to it.
- `Propagation.NESTED`, `@Async`, and `@Scheduled` do not exist yet.
- Database sessions use UTC. A `LocalDateTime` for a `TIMESTAMP` column is therefore in UTC, whatever the time zone of the machine.
- Values from the database are never truncated or rounded to fit a type. If the MySQL server sends nothing for five minutes, the statement is stopped (`socketTimeout` in the URL, in milliseconds).
- After a deadlock, MySQL has rolled back the transaction. Continuing it is an error, instead of committing only the remaining statements.
- After an error, PostgreSQL ignores the rest of the transaction. Committing it is an error, instead of a silent rollback.
- PostgreSQL statements are always prepared, so a string can contain only one statement.
- `RedisTemplate` has no default serializer, because Java serialization is unsafe. In a pipeline or transaction, use the parameter of the callback instead of the template.
- Redis transactions are sent as a whole when `exec()` is called. If a watched key has changed, `exec()` returns an empty list.

## Project structure

Summar Loom is a multi-project Gradle build with one repository and one version. Each project under `modules/` is also one JPMS module, so applications can pick only what they need.

Modules marked with ○ are planned.

```text
summar-loom/
├── settings.gradle
├── gradle/
│   ├── wrapper/
│   ├── libs.versions.toml           # Versions of test-only libraries
│   └── verification-metadata.xml    # Checksums of everything the build downloads
├── build-logic/                     # Shared build conventions, using Gradle core plugins only
├── modules/
│   ├── summar-core/                 # Connections, connection pool, deadlines, bounded buffers
│   ├── summar-logging/              # Structured logging, MDC
│   ├── summar-json/                 # JSON reading and writing, record and JavaBean mapping
│   ├── summar-http/                 # HTTP types and codec shared by server and client
│   ├── summar-http-server/          # HTTP server
│   ├── summar-context/              # Dependency injection, configuration, application startup
│   ├── summar-security/             # Password hashing
│   ├── summar-web/                  # Controllers, validation, web server auto-configuration
│   ├── summar-http-client/        ○ # HTTP client
│   ├── summar-sql/                  # Templates, transactions
│   ├── summar-postgres/             # PostgreSQL driver
│   ├── summar-mysql/                # MySQL driver
│   ├── summar-redis/                # Redis client for single servers and clusters
│   ├── summar-elasticsearch/      ○ # Elasticsearch client
│   ├── summar-actuator/           ○ # Health checks, metrics
│   ├── summar-test/               ○ # Testing support for applications
│   └── summar-bom/                ○ # Aligns the versions of all modules
├── specs/                           # Quint specifications, grouped by area
│   ├── http/http1.qnt, server.qnt
│   ├── core/pool.qnt
│   ├── mysql/session.qnt
│   ├── postgres/session.qnt
│   ├── redis/session.qnt, cluster.qnt
│   ├── web/session.qnt
│   ├── vulnerability-survey.md      # Which properties to specify, learned from known vulnerabilities
│   ├── verify.sh                    # Verifies all specifications
│   └── generate-traces.sh           # Regenerates the traces for the conformance tests
├── verification/                  ○ # Fuzzing, tests against real servers, benchmarks
├── examples/
│   └── todo-api/
└── docs/                          ○ # Decision records, protocol references, assurance levels
```

### Naming

| Item | Convention | Example |
|---|---|---|
| Group ID | `dev.todaka.summarloom` | `dev.todaka.summarloom` |
| Artifact ID | `summar-<name>` | `summar-http-server` |
| Package and JPMS module | `dev.todaka.summarloom.<name>` | `dev.todaka.summarloom.http.server` |

### Module dependencies

Dashed boxes are planned.

```mermaid
graph TD
  web[summar-web] --> context[summar-context]
  web --> json[summar-json]
  web --> server[summar-http-server]
  server --> http[summar-http]
  client[summar-http-client] --> http
  es[summar-elasticsearch] --> client
  es --> json
  pg[summar-postgres] --> sql[summar-sql]
  my[summar-mysql] --> sql
  sql --> context
  redis[summar-redis] --> context
  redis --> json
  http --> core[summar-core]
  json --> core
  context --> core
  context --> logging[summar-logging]
  security[summar-security]
  server --> logging

  classDef planned stroke-dasharray: 5 5
  class client,es planned
```

These boundaries must hold:

- Dependencies follow the arrows only, with no cycles.
- `summar-security` depends on nothing.
- `summar-logging` depends on nothing. Other modules log through `System.Logger`, so that those below `summar-context` also work without it.
- `summar-context` knows nothing about the web. Command line applications can use it on its own.
- Libraries contribute beans through the `AutoConfiguration` service, and applications can replace them with their own beans.
- `summar-web` and the database drivers do not depend on each other.
- `summar-sql` contains only what databases genuinely share. Features such as `COPY` and `LISTEN/NOTIFY` will be exposed by the driver itself, not reduced to a lowest common denominator.
- Internal packages are never exported, except to other Summar Loom modules by name.

Protocol implementations have three layers: a **codec** (bytes to and from messages), a **state machine** (transitions with no I/O), and a **transport** (sockets and deadlines). Codecs are verified by fuzzing, state machines against Quint, and transports with real servers. This separation is what makes the verification strategy work.

### Build

- Gradle with the Groovy DSL, using a Java 25 toolchain. Shared conventions live in `build-logic/` as precompiled script plugins.
- Only plugins bundled with Gradle are allowed, such as `java-library`, `java-platform`, `maven-publish`, and `signing`. The Groovy DSL is chosen because the `kotlin-dsl` plugin has to be downloaded separately.
- The Gradle distribution is pinned by checksum in the wrapper configuration, and test libraries are pinned through dependency verification.
- Artifacts will be published in Maven format, so both Maven and Gradle projects can use them.
- `./gradlew build` compiles everything, runs all tests, and checks the dependencies. It requires JDK 25. The tests that need a database are skipped unless environment variables such as `SUMMAR_POSTGRES_TEST_URL` are set; see `PostgresIntegrationTest`, `MySqlIntegrationTest`, and `RedisOperationsTest`. CI runs them with the oldest and the newest supported version of each database.

## Scope

"Planned" means before the first stable release; "Later" lists candidates for afterwards. For external servers, we target versions still supported by their maintainers.

| Area | Available | Planned | Later |
|---|---|---|---|
| HTTP server | HTTP/1.1, TLS, keep-alive, streaming, graceful shutdown | Multipart, SSE | HTTP/2, WebSocket |
| JSON | RFC 8259, records, JavaBeans, depth and number limits | Sealed interfaces, streaming | JSON Schema |
| Web | Routing, filters, interceptors, validation, error handling, sessions, CSRF protection | CORS, static files | OpenAPI, OIDC / JWT verification |
| Application | Dependency injection, configuration, lifecycle, events, structured logging | `@Scheduled`, `@Async`, metrics, trace context, health checks | OTLP export |
| Security | Password hashing with PBKDF2 | — | Authorization rules |
| HTTP client | — | HTTP/1.1, TLS, connection pooling, redirects, proxies, deadlines, safe retries | HTTP/2 |
| PostgreSQL | Protocol 3.0, TLS, SCRAM-SHA-256 with channel binding, prepared statements, arrays, streaming, cancellation on timeout | — | `COPY`, `LISTEN/NOTIFY`, pipelining |
| SQL | Connection pool, templates, transactions | Migrations, savepoints | — |
| MySQL | Protocol 4.1, TLS, `caching_sha2_password`, prepared statements, streaming, stopping statements on timeout | — | Multiple result sets, compression |
| Redis | RESP3, TLS, ACL authentication, cluster, pipelining, `MULTI` and `WATCH`, Lua, Pub/Sub | — | Sentinel, Streams, reading from replicas, sharded Pub/Sub |
| Elasticsearch | — | Document CRUD, search, bulk, PIT, API key authentication, multiple nodes | Typed Query DSL |

### Coming from Spring Boot

| Spring Boot | Summar Loom |
|---|---|
| Spring Framework core, `application.yml` | `summar-context` |
| Spring MVC + Hibernate Validator | `summar-web` |
| Spring Security Crypto (`PasswordEncoder`) | `summar-security` |
| Tomcat | `summar-http-server` |
| Jackson | `summar-json` |
| SLF4J + Logback | `summar-logging` |
| JdbcTemplate / JdbcClient + HikariCP | `summar-sql` |
| Connector/J | `summar-mysql` |
| PostgreSQL JDBC driver | `summar-postgres` |
| Spring Data Redis + Lettuce | `summar-redis` |
| Spring Data Elasticsearch | `summar-elasticsearch` (planned) |
| RestClient | `summar-http-client` (planned) |
| Flyway / Liquibase | Migrations in `summar-sql` (planned) |
| Actuator | `summar-actuator` (planned) |

## Concurrency model

- **One virtual thread per connection.** It serves the requests of the connection one after the other. Virtual threads are never pooled; the number of connections is limited instead.
- **Queues are bounded too (planned).** When a pool is exhausted, callers wait until their deadline. Once the waiter limit is reached, further callers fail immediately.
- **Deadlines propagate (planned).** The request deadline is carried in a `ScopedValue`, so database and outbound HTTP calls cannot outlast the time remaining.
- **Cancellation uses interruption.** A connection interrupted during I/O never returns to the pool.
- **Pinning is avoided.** JDK 24 removed most pinning caused by `synchronized`, but cases such as native calls remain, so they need to be watched for with JFR.

## Verification with Quint

### What is actually proven

Quint verifies **a model of the design**, not the Java code. A verified specification does not prove that the implementation is free of bugs. We therefore ask two separate questions:

1. **Is the specification right?** Model checking and proofs establish that the required properties hold in the model.
2. **Does the implementation follow it?** Execution traces generated by Quint (in ITF format) are replayed against the Java state machines, comparing the state at every step.

The second step is testing, not proof. Instead of simply claiming to be "proven", we will publish the assurance level of each property in `docs/assurance.md`:

| Level | Method | What it tells you |
|---|---|---|
| L1 Simulation | `quint run` | No counterexample was found in randomly sampled executions |
| L2 Model checking | `quint verify` (TLC / Apalache) | No counterexample exists at a fixed model size: across all reachable states with TLC, or up to a given number of steps with Apalache |
| L3 Inductive invariant | `quint verify --inductive-invariant` | The property holds at a fixed model size for any number of steps |
| L4 Theorem proving | `quint verify --backend veil` (Lean) | The property holds for any model size, such as any number of connections |

A stable release requires every safety property to reach L3 or higher and the corresponding implementation to pass trace replay. L4 will start with core components such as the connection pool. We have not evaluated the Veil backend yet and will assess its practicality early.

### Properties

| Specification | Key properties |
|---|---|
| Connection pool | A connection is never leased to two tasks at once. The limit is never exceeded. Connections with unfinished work are never reused. Waiters eventually make progress |
| PostgreSQL / MySQL session | A response never reaches the wrong query. After an error, the session resynchronizes or is discarded. Required TLS never falls back to plaintext |
| Transactions | A connection with an open transaction is never returned to the pool. An unknown commit outcome is never treated as success or failure |
| PostgreSQL cancellation | A late cancellation never stops the next user's query |
| Redis session | Responses match the order of requests. Push notifications are never mistaken for ordinary responses. A connection that still watches keys is never reused |
| Redis cluster | No command runs twice, or on a node that does not have the key. The result reported to the caller is the truth, or says that it is unknown |
| HTTP/1.1 connection | A leftover body is never parsed as the next request. Each request gets exactly one final response, unless the connection closes |
| HTTP server | Every connection returns its permit exactly once, after its socket is closed. Nothing blocks forever, whatever the client does. Shutdown finishes, does not cut requests before the time is up, and leaves nothing behind |
| Web session | A session that was ended does not come back, and a user who was logged out is not logged in again, whatever other requests of the client do at the same time |
| HTTP client / Elasticsearch | Non-idempotent requests that may have been processed are never retried automatically |
| Shutdown | After new work stops being accepted, dependencies stay open until in-flight work finishes or the deadline passes |

### Current state

| Specification | Level | Implementation |
|---|---|---|
| [`specs/http/http1.qnt`](specs/http/http1.qnt) | L3 | `Http1ConnectionState` |
| [`specs/http/server.qnt`](specs/http/server.qnt) | L3, for 2 permits | `HttpServer` and `ServerConnection`, compared by reading only |
| [`specs/core/pool.qnt`](specs/core/pool.qnt) | L3, for 2 connections and 4 tasks | `PoolState` |
| [`specs/mysql/session.qnt`](specs/mysql/session.qnt) | L3 | `SessionState` |
| [`specs/postgres/session.qnt`](specs/postgres/session.qnt) | L3 | `SessionState` |
| [`specs/redis/session.qnt`](specs/redis/session.qnt) | L3 | `SessionState` |
| [`specs/redis/cluster.qnt`](specs/redis/cluster.qnt) | L3, for 3 nodes and 5 redirects | `Redirects` |
| [`specs/web/session.qnt`](specs/web/session.qnt) | L3, for 4 keys and 3 requests | `WebSession` and `MemorySessionRepository` |

Every build replays 100 traces of each specification against the implementation, except for `server.qnt`: the server has no separate state machine to replay them against. That shutdown finishes and that closing connections return everything is checked with TLC, assuming that threads make progress. That waiting tasks are eventually served is not verified yet; the pool specification shows only that nobody waits while a connection is available. The cluster specification assumes that a slot begins to move at most once while a command is running; with more moves, the protocol of Redis itself allows a command to reach a node that has given the key away.

The other specifications are written together with their modules. CI verifies the specifications and checks that the traces are up to date. To do the same locally after changing a specification, run this with Node.js and Java installed:

```sh
./specs/verify.sh
./specs/generate-traces.sh
```

### Example specification

A simplified version of the connection pool:

```quint
module pool {
  pure val MAX = 2
  var idle: Set[int]            // Idle connections
  var leased: int -> int        // Connection -> task holding it
  var dirty: Set[int]           // Connections whose query is not known to be complete

  val TASKS = 1.to(3)
  val CONNS = 1.to(MAX + 1)     // One extra, so that exceeding the limit is expressible
  val open = idle.union(leased.keys())
  def without(c) = leased.keys().exclude(Set(c)).mapBy(x => leased.get(x))

  action init = all { idle' = Set(), leased' = Map(), dirty' = Set() }

  action connect(c, t) = all {
    not(c.in(open)), open.size() < MAX,
    idle' = idle, leased' = leased.put(c, t), dirty' = dirty,
  }
  action acquire(c, t) = all {
    c.in(idle),
    idle' = idle.exclude(Set(c)), leased' = leased.put(c, t), dirty' = dirty,
  }
  action use(c) = all {
    c.in(leased.keys()),
    idle' = idle, leased' = leased, dirty' = dirty.union(Set(c)),
  }
  action complete(c) = all {
    c.in(leased.keys()),
    idle' = idle, leased' = leased, dirty' = dirty.exclude(Set(c)),
  }
  action release(c) = all {     // Return only connections known to be clean
    c.in(leased.keys()), not(c.in(dirty)),
    idle' = idle.union(Set(c)), leased' = without(c), dirty' = dirty,
  }
  action discard(c) = all {     // Drop connections after a disconnect or interruption
    c.in(leased.keys()),
    idle' = idle, leased' = without(c), dirty' = dirty.exclude(Set(c)),
  }

  action step = {
    nondet c = CONNS.oneOf()
    nondet t = TASKS.oneOf()
    any { connect(c, t), acquire(c, t), use(c), complete(c), release(c), discard(c) }
  }

  val safety = and {
    idle.intersect(leased.keys()) == Set(),   // Never both idle and leased
    open.size() <= MAX,                       // Never exceed the limit
    idle.intersect(dirty) == Set(),           // Never reuse unfinished connections
  }
}
```

You can try this example today. Save it as `pool.qnt` and run the following with Node.js and Java installed (tested with Quint 0.35.0):

```sh
npx @informalsystems/quint@0.35.0 verify pool.qnt --backend=tlc --invariant=safety
```

If you remove the `not(c.in(dirty))` condition from `release`, Quint reports a counterexample showing the steps that violate `safety`.

### Beyond Quint

| Target | Method |
|---|---|
| HTTP, JSON, and database protocol parsers | Fuzzing, round-trip tests, corpora of malformed input |
| Value conversion (dates, numbers, character encodings) | Boundary tests, round trips through real servers |
| Disconnects, delays, and fragmented packets | Tests through a fault-injecting proxy |
| Compatibility with real servers | Integration tests for each supported version |
| Memory and performance | Long-running tests, benchmark regression detection |

## Security

- Certificate and hostname verification are on by default. A connection that requires TLS never falls back to plaintext.
- Ambiguous HTTP messages, such as those with both `Content-Length` and `Transfer-Encoding`, are rejected rather than guessed at.
- Headers, bodies, JSON depth, and database message lengths are limited. Memory is never allocated on the strength of a declared length alone.
- MySQL `LOCAL INFILE` requests are refused.
- With SCRAM, PostgreSQL servers must prove that they know the password too. A plaintext password is never sent without TLS.
- A warning is logged if a Redis password is sent to another machine without TLS.
- Java serialization is not used, and JSON input can never select arbitrary classes to instantiate.
- Credentials and bind values never appear in logs or exception messages.
- Before the first stable release, we will set up private vulnerability reporting, a supported-versions policy, and an advisory process.
- Releases will be signed, reproducible, and accompanied by an SBOM.

The build enforces zero dependencies. A custom Gradle check fails if a published module's runtime classpath contains anything other than Summar Loom modules, and the module descriptors list every JDK module in use. So far, that is `java.base` alone.

## Developing with AI

AI will write much of the implementation. That is neither evidence of quality nor an excuse for its absence. Work proceeds in this order:

1. **Research.** Define the scope from public protocol specifications and record it with sources in `docs/protocols/`.
2. **Specify.** Write the state transitions and required properties in Quint. **A human reviews whether the properties are the right ones.**
3. **Verify the specification.** Revise the design until no counterexamples remain. Break the specification on purpose to confirm that the properties detect it.
4. **Implement.** Build the codec, then the state machine, then the transport.
5. **Check conformance.** Pass trace replay, fuzzing, and integration tests.
6. **Review.** A human reads the diff, with particular attention to authentication, TLS, and parsers.

When the specification and implementation disagree, never weaken a property just to make tests pass. Record the reason for any property change in an ADR. Do not port source code from existing drivers; implement from public specifications and the observed behavior of real servers.

## Roadmap

The order reflects dependencies and risk. We first build a complete slice through PostgreSQL to find out whether this way of working holds up, then broaden the scope.

| Milestone | Contents | Done when |
|---|---|---|
| M0 Foundation | Build, CI, dependency checks, trace replay, connection pool specification and implementation (done) | CI runs the full path from specification to implementation |
| M1 Minimal web | core, json, HTTP/1.1 server, context, web (done) | A sample JSON API runs and shuts down safely |
| M2 PostgreSQL | sql and `@Transactional` (done), postgres (done), migrations | A sample CRUD application runs, and disconnect and cancellation tests pass |
| M3 HTTP client | http-client, elasticsearch | Retry and node failure tests pass |
| M4 More data stores | mysql and redis (done) | Integration tests pass for all supported versions |
| M5 Stabilization | Remaining web features, security review, performance, API cleanup, documentation | The verification requirements for a stable release are met |
| Later | HTTP/2, WebSocket, OIDC, and more | — |

After M0 and M2, we will compare the verification effort with the defects it found and decide whether to continue or adjust the approach.

## Open questions

- **Reflection:** controllers, beans, and JSON use reflection for now. After measuring it, we may generate code with the Class-File API, which `@Configuration` classes already use.
- **JDK baseline:** the minimum is Java 25. Whether to raise it will be decided when the next LTS is released.

## License

[MIT](LICENSE)
