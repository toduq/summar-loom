# Summar Loom

**A Java web framework that runs on nothing but the JDK, built for virtual threads.**

Summar Loom implements its own HTTP server, JSON library, HTTP client, and drivers for PostgreSQL, MySQL, Redis, and Elasticsearch, with zero external runtime dependencies. Concurrency and protocol state transitions are specified in [Quint](https://github.com/quint-co/quint), and the implementation is checked against those verified specifications.

> [!IMPORTANT]
> **This project is in the design phase. There is no working code yet.** This README doubles as the design document: unless noted otherwise, the APIs, modules, and commands below are planned, not available.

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
| Explicit wiring | No classpath scanning, annotation-based DI, AOP proxies, or auto-configuration. Read `main` to see how the application is assembled |
| Mandatory limits and deadlines | Every I/O operation has a deadline; every buffer, queue, and pool has a limit. Nothing is unbounded by default |
| Fail safe | Connections in an uncertain state are discarded, never reused. An unknown outcome is never reported as success or failure |

"Zero dependencies" is a promise about the artifacts users receive. Building and testing use tools such as Gradle, JUnit, Quint, and Docker, but none of them appear as dependencies of the published JARs and metadata.

### Non-goals

- Compatibility with the Servlet, JDBC, or Spring APIs
- An ORM (we stop at SQL and record mapping)
- Reactive or asynchronous APIs
- Support for Java 24 or earlier
- Custom implementations of TLS or cryptographic algorithms
- HTTP/3 (the JDK has no public QUIC API)

## What it should feel like

```java
import module dev.todaka.summarloom.app;
import module dev.todaka.summarloom.postgres;
import module dev.todaka.summarloom.web;

record User(long id, String name) {}
record CreateUser(String name) {}

void main() {
    var config = Config.fromEnv();

    var db = Postgres.open(config.require("DATABASE_URL"), options -> options
            .maxConnections(20)
            .acquireTimeout(Duration.ofSeconds(2))
            .queryTimeout(Duration.ofSeconds(5)));

    var router = Router.create()
            .use(Middleware.requestId(), Middleware.accessLog())
            .get("/users/{id}", req -> db
                    .query("SELECT id, name FROM users WHERE id = $1", req.path("id").asLong())
                    .optional(User.class)
                    .map(Response::json)
                    .orElseGet(Response::notFound))
            .post("/users", req -> {
                var input = req.json(CreateUser.class);
                var user = db.transaction(tx -> tx
                        .query("INSERT INTO users (name) VALUES ($1) RETURNING id, name", input.name())
                        .single(User.class));
                return Response.created("/users/" + user.id(), user);
            });

    // On SIGTERM: stop accepting requests, wait for in-flight requests, then close db
    App.create()
            .manage(db)
            .http(8080, router)
            .run();
}
```

- Values are always sent as bind parameters, separately from the SQL. They are never interpolated into the statement.
- A transaction commits when the block returns normally and rolls back when it throws.
- If the connection drops before the commit is acknowledged, a dedicated `CommitUnknownException` reports that the outcome is unknown.

## Project structure

Summar Loom is a multi-project Gradle build with one repository and one version. Each project under `modules/` is also one JPMS module, so applications can pick only what they need.

```text
summar-loom/
├── settings.gradle
├── gradle/
│   ├── wrapper/
│   ├── libs.versions.toml         # Versions of test-only libraries
│   └── verification-metadata.xml  # Checksums of everything the build downloads
├── build-logic/                   # Shared build conventions, using Gradle core plugins only
├── bom/                           # summar-bom: aligns the versions of all modules
├── modules/
│   ├── summar-core/               # Connections, TLS, deadlines, bounded buffers, pooling, telemetry API
│   ├── summar-json/               # JSON reading and writing, record mapping
│   ├── summar-http/               # HTTP types and codec shared by server and client
│   ├── summar-http-server/        # HTTP server
│   ├── summar-http-client/        # HTTP client
│   ├── summar-sql/                # Rows, record mapping, transactions, migrations
│   ├── summar-postgres/           # PostgreSQL driver
│   ├── summar-mysql/              # MySQL driver
│   ├── summar-redis/              # Redis driver
│   ├── summar-elasticsearch/      # Elasticsearch client
│   ├── summar-web/                # Routing, middleware, validation, authentication building blocks
│   ├── summar-app/                # Configuration, startup and shutdown, health checks
│   └── summar-test/               # Testing support for applications
├── specs/                         # Quint specifications, grouped by area
│   ├── core/                      #   pool.qnt, deadline.qnt
│   ├── http/                      #   http1.qnt, http2.qnt, client_retry.qnt
│   ├── postgres/                  #   session.qnt, cancel.qnt
│   ├── mysql/                     #   session.qnt
│   ├── redis/                     #   pipeline.qnt
│   ├── elasticsearch/             #   retry.qnt
│   └── app/                       #   shutdown.qnt
├── verification/                  # Verification code, never published
│   ├── conformance/               #   Replays Quint traces against the implementation
│   ├── fuzz/                      #   Parser fuzzing and regression corpora
│   ├── integration/               #   Tests against real servers
│   └── benchmarks/
├── examples/                      # Sample applications
└── docs/
    ├── adr/                       # Architecture decision records
    ├── protocols/                 # Protocol references and supported scope
    └── assurance.md               # Verification status of each property
```

### Naming

| Item | Convention | Example |
|---|---|---|
| Group ID | `dev.todaka.summarloom` | `dev.todaka.summarloom` |
| Artifact ID | `summar-<name>` | `summar-http-server` |
| Package and JPMS module | `dev.todaka.summarloom.<name>` | `dev.todaka.summarloom.http.server` |

### Module dependencies

```mermaid
graph TD
  app[summar-app] --> server[summar-http-server]
  web[summar-web] --> json[summar-json]
  web --> http[summar-http]
  server --> http
  client[summar-http-client] --> http
  es[summar-elasticsearch] --> client
  es --> json
  pg[summar-postgres] --> sql[summar-sql]
  my[summar-mysql] --> sql
  sql --> core[summar-core]
  redis[summar-redis] --> core
  http --> core
  json --> core
```

These boundaries must hold:

- Dependencies follow the arrows only, with no cycles.
- `summar-web` knows nothing about the server implementation, so handlers can be tested without sockets.
- `summar-web` and the database drivers do not depend on each other. Each driver is usable on its own.
- `summar-sql` contains only what databases genuinely share. Features such as `COPY` and `LISTEN/NOTIFY` are exposed by the driver itself, not reduced to a lowest common denominator.
- Internal packages are never exported.

Each driver has three layers: a **codec** (bytes to and from messages), a **state machine** (transitions with no I/O), and a **transport** (sockets and deadlines). Codecs are verified by fuzzing, state machines against Quint, and transports with real servers. This separation is what makes the verification strategy work.

### Build

- Gradle with the Groovy DSL, using a Java 25 toolchain. Shared conventions live in `build-logic/` as precompiled script plugins.
- Only plugins bundled with Gradle are allowed, such as `java-library`, `java-platform`, `maven-publish`, and `signing`. The Groovy DSL is chosen because the `kotlin-dsl` plugin has to be downloaded separately.
- The Gradle distribution is pinned by checksum in the wrapper configuration, and test libraries are pinned through dependency verification.
- Artifacts are published in Maven format, so both Maven and Gradle projects can use them.

## Scope

"Initial" means before the first stable release; "Later" lists candidates for afterwards. For external servers, we target versions still supported by their maintainers.

| Area | Initial | Later |
|---|---|---|
| HTTP server | HTTP/1.1, TLS, keep-alive, streaming, multipart, SSE, graceful shutdown | HTTP/2, WebSocket |
| HTTP client | HTTP/1.1, TLS, connection pooling, redirects, proxies, deadlines, safe retries | HTTP/2 |
| JSON | RFC 8259, records and sealed interfaces, streaming, depth and size limits | JSON Schema |
| PostgreSQL | Protocol 3.0, TLS, SCRAM-SHA-256, extended queries, prepared statements, cursors, cancellation | `COPY`, `LISTEN/NOTIFY`, pipelining |
| MySQL | Protocol 4.1, TLS, `caching_sha2_password`, prepared statements, streaming | Multiple result sets |
| Redis | RESP2 / RESP3, TLS, ACL authentication, pipelining, `MULTI`, Lua, Pub/Sub | Cluster, Sentinel, Streams |
| Elasticsearch | Document CRUD, search, bulk, PIT, API key authentication, multiple nodes | Typed Query DSL |
| Web | Routing, middleware, validation, CORS, CSRF, cookies, sessions, static files | OpenAPI, OIDC / JWT verification |
| Operations | Environment and file configuration, structured logging, metrics, trace context, health checks | OTLP export, scheduled jobs |

### Coming from Spring Boot

| Spring Boot | Summar Loom |
|---|---|
| Spring MVC + Tomcat | `summar-web` + `summar-http-server` |
| Jackson | `summar-json` |
| JdbcTemplate + HikariCP + JDBC driver | `summar-postgres` / `summar-mysql` (pool included) |
| `@Transactional` | `db.transaction(tx -> ...)` |
| Spring Data Redis / Elasticsearch | `summar-redis` / `summar-elasticsearch` |
| RestClient | `summar-http-client` |
| Flyway / Liquibase | Migrations in `summar-sql` |
| DI container | Constructors and `main` |
| `application.yml` + Actuator | `summar-app` |

## Concurrency model

- **One virtual thread per request.** Virtual threads are never pooled. Concurrent work and connections are limited explicitly instead.
- **Queues are bounded too.** When a pool is exhausted, callers wait until their deadline. Once the waiter limit is reached, further callers fail immediately.
- **Deadlines propagate.** The request deadline is carried in a `ScopedValue`, so database and outbound HTTP calls cannot outlast the time remaining.
- **Cancellation uses interruption.** A connection interrupted during I/O never returns to the pool.
- **Pinning is avoided.** JDK 24 removed most pinning caused by `synchronized`, but cases such as native calls remain, so we monitor for it with JFR.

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
| Redis pipeline | Responses match the order of requests. Push notifications are never mistaken for ordinary responses |
| HTTP/1.1 connection | A leftover body is never parsed as the next request. Each request gets exactly one final response, unless the connection closes |
| HTTP client / Elasticsearch | Non-idempotent requests that may have been processed are never retried automatically |
| Shutdown | After new work stops being accepted, dependencies stay open until in-flight work finishes or the deadline passes |

### Example specification

A simplified connection pool:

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
- Java serialization is not used, and JSON input can never select arbitrary classes to instantiate.
- Credentials and bind values never appear in logs or exception messages.
- Before the first stable release, we will set up private vulnerability reporting, a supported-versions policy, and an advisory process.
- Releases will be signed, reproducible, and accompanied by an SBOM.

CI enforces zero dependencies. A custom Gradle check fails the build if a published module's runtime classpath contains anything other than Summar Loom modules, and `jdeps` detects references to JDK modules that are not on the allowlist.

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
| M0 Foundation | Build, CI, dependency checks, connection pool specification and implementation, trace replay | CI runs the full path from specification to implementation |
| M1 Minimal web | core, json, HTTP/1.1 server, web, app | A sample JSON API runs and shuts down safely |
| M2 PostgreSQL | sql, postgres, migrations | A sample CRUD application runs, and disconnect and cancellation tests pass |
| M3 HTTP client | http-client, elasticsearch | Retry and node failure tests pass |
| M4 More data stores | redis, mysql | Integration tests pass for all supported versions |
| M5 Stabilization | Security review, performance, API cleanup, documentation | The verification requirements for a stable release are met |
| Later | HTTP/2, WebSocket, OIDC, Redis Cluster, and more | — |

After M0 and M2, we will compare the verification effort with the defects it found and decide whether to continue or adjust the approach.

## Open questions

- **Record mapping:** start with reflection, measure it, then consider code generation with the Class-File API.
- **JDK baseline:** the minimum is Java 25. Whether to raise it will be decided when the next LTS is released.

## License

[MIT](LICENSE)
