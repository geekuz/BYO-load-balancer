# Build Your Own Load Balancer (Java)

A from-scratch HTTP load balancer in plain Java 21 — **no frameworks, no
third-party runtime dependencies**, just `java.net` sockets and the JDK HTTP
client. It is my solution to the
[Coding Challenges "Build Your Own Load Balancer"](https://codingchallenges.fyi/challenges/challenge-load-balancer)
challenge.

A load balancer (LB) sits in front of a pool of identical backend servers. It
accepts client requests, forwards each one to one of the backends, relays the
backend's response back to the client, and stops sending traffic to backends
that look unhealthy. This project implements all of that:

- **Step 1** — accept connections, forward to a backend, return the response, handle clients concurrently.
- **Step 2** — distribute requests across multiple backends using **round-robin** scheduling.
- **Step 3** — run periodic **health checks**, drop unhealthy backends from rotation, and add them back automatically when they recover.

---

## Table of contents

1. [How a load balancer works (the big picture)](#how-a-load-balancer-works-the-big-picture)
2. [Architecture & request lifecycle](#architecture--request-lifecycle)
3. [Component-by-component walkthrough](#component-by-component-walkthrough)
4. [The concurrency model](#the-concurrency-model)
5. [Round-robin scheduling, explained](#round-robin-scheduling-explained)
6. [Health checking, explained](#health-checking-explained)
7. [HTTP forwarding mechanics](#http-forwarding-mechanics)
8. [Build & run](#build--run)
9. [Try it yourself (end-to-end walkthrough)](#try-it-yourself-end-to-end-walkthrough)
10. [Configuration reference](#configuration-reference)
11. [Tests](#tests)
12. [Design decisions, limitations & next steps](#design-decisions-limitations--next-steps)

---

## How a load balancer works (the big picture)

```
                        ┌──────────────────────────────┐
                        │        Load Balancer          │
                        │     (this program, :8080)      │
   client ──request──▶  │                                │ ──▶ backend #1 (:8081)
   client ──request──▶  │  pick a healthy backend, then  │ ──▶ backend #2 (:8082)
   client ──request──▶  │  forward & relay the response  │ ──▶ backend #3 (:8083)
                        │                                │
                        │  ▲ background health checker   │
                        │  └─ probes backends on a timer │
                        └──────────────────────────────┘
```

The clients think they are talking to a single server. In reality the LB is a
reverse proxy that spreads the load over many interchangeable backends, which
gives you **horizontal scalability** (add more backends to handle more traffic)
and **fault tolerance** (one backend dying doesn't take the service down).

---

## Architecture & request lifecycle

What happens, end to end, when a request arrives:

```
1. main thread: ServerSocket.accept() returns a client Socket
2. main thread: hand the socket to a worker thread and immediately loop back to accept()
        │
        ▼  (worker thread)
3. read & parse the client's HTTP request          → HttpRequest.read()
4. log the request line
5. ask the pool for the next healthy backend        → BackendPool.next()
        │
        ├── none healthy?  → write "503 Service Unavailable" to the client, done
        │
        ▼
6. open a TCP socket to the chosen backend
7. write the (lightly rewritten) request to it       → HttpRequest.toBytesFor()
8. stream the backend's response bytes back to client
        │
        ├── backend connection fails? → write "502 Bad Gateway" to the client
        │
        ▼
9. close both sockets, log the result

Meanwhile, on a separate timer thread (the whole time):
   every N seconds → HealthChecker probes each backend with an HTTP GET and
   flips its healthy flag, which step 5 reads on the next request.
```

The two flows — request handling and health checking — run on **independent
threads** and communicate through one piece of shared state: each backend's
`healthy` flag (an `AtomicBoolean`). The health checker writes it; request
threads read it. No locks are needed.

---

## Component-by-component walkthrough

All source lives under `src/main/java/org/example/`. Each class has one job and
is small on purpose (the largest is ~160 lines).

| File | Responsibility |
|------|----------------|
| `Main.java` | Entry point. Parses CLI args, prints usage/help, starts the server. |
| `lb/Config.java` | Immutable configuration parsed from command-line flags, with defaults. |
| `lb/Backend.java` | One backend server: its `host`/`port` (immutable identity) + a thread-safe `healthy` flag. |
| `lb/BackendPool.java` | Holds all backends and implements **round-robin selection over the healthy ones**. |
| `lb/HttpRequest.java` | Minimal HTTP/1.1 request reader + serialiser used when forwarding. |
| `lb/ConnectionHandler.java` | Handles one client connection: read → select → forward → relay. Runs on a worker thread. |
| `lb/HealthChecker.java` | Background task that periodically probes every backend and updates its health flag. |
| `lb/LoadBalancer.java` | Wires everything together: the listening socket, the worker pool, and the health checker. |

### `Backend` — a server + its health

```java
private final String host;
private final int port;
private final AtomicBoolean healthy = new AtomicBoolean(true);
```

`host` and `port` never change, so they're `final`. Health *does* change over
time and is read/written from multiple threads, so it lives in an
`AtomicBoolean`. Backends **start healthy** so the LB is usable immediately,
before the first health-check cycle has run. `Backend.parse()` accepts
`host:port`, `http://host:port`, or bare `host` (defaulting to port 80).

### `BackendPool` — the rotation

Owns the fixed list of backends and a single shared `AtomicInteger` cursor.
`next()` returns the next healthy backend (or `Optional.empty()` if every
backend is down). See [Round-robin scheduling](#round-robin-scheduling-explained).

### `ConnectionHandler` — one request, start to finish

A `Runnable` created per accepted connection. It reads the request, logs it,
asks the pool for a backend, and either forwards the request or returns an
error status (`503` if nothing is healthy, `502` if the chosen backend is
unreachable). See [HTTP forwarding mechanics](#http-forwarding-mechanics).

### `HealthChecker` — the watchdog

A single-threaded `ScheduledExecutorService` that probes each backend on a
fixed interval and flips its health flag. See
[Health checking](#health-checking-explained).

### `LoadBalancer` — the conductor

Constructs the pool, the worker thread pool, and the health checker, then runs
the accept loop. Registers a JVM shutdown hook so `Ctrl-C` stops the health
checker and worker pool cleanly.

---

## The concurrency model

The challenge explicitly calls for handling multiple simultaneous clients. This
project uses the classic **thread-per-connection** model backed by a pool:

- The **main thread** does nothing but `accept()` connections in a tight loop
  and immediately submit each one to a worker pool. Keeping this loop tiny lets
  it absorb bursts of connecting clients without falling behind.
  (`LoadBalancer.start()`)
- A **cached thread pool** (`Executors.newCachedThreadPool()`) runs one
  `ConnectionHandler` per connection. Each handler does blocking socket I/O
  (read request, connect upstream, stream response), which is fine because each
  lives on its own thread. The pool reuses idle threads and grows on demand.
- The **health checker** runs on its own dedicated daemon thread, completely
  decoupled from request handling.

The only cross-thread shared state is each `Backend`'s `AtomicBoolean healthy`
flag plus the pool's `AtomicInteger` cursor — both lock-free. There are no
shared mutable collections on the hot path, so there's nothing to synchronize.

> **Why blocking I/O and not NIO/async?** For a learning project, thread-per-
> connection is dramatically simpler to read and reason about, and it comfortably
> handles thousands of concurrent connections on a modern JVM. An async/NIO
> rewrite is listed under [next steps](#design-decisions-limitations--next-steps).

---

## Round-robin scheduling, explained

Round-robin means: send request 1 to server A, request 2 to server B, request 3
to server C, request 4 back to server A, and so on — cycling through the list.

The naive implementation is `servers[counter++ % servers.length]`. The twist
this challenge adds is that **some servers may be unhealthy and must be
skipped**. The subtle question is *how* you skip them.

This project round-robins over the **currently-healthy subset**, not over the
full list (`BackendPool.next()`):

```java
public Optional<Backend> next() {
    List<Backend> healthy = backends.stream().filter(Backend::isHealthy).toList();
    if (healthy.isEmpty()) {
        return Optional.empty();
    }
    int index = Math.floorMod(cursor.getAndIncrement(), healthy.size());
    return Optional.of(healthy.get(index));
}
```

Why this and not "scan forward from the cursor until you hit a healthy one"?
Consider backends `[A, B, C]` with **B down**:

| Strategy | Resulting sequence | Fairness |
|----------|--------------------|----------|
| Scan-forward (skip B, take next) | `A, C, C, A, C, C, …` | ❌ C gets B's turn too — double the load |
| Round-robin over healthy subset (this project) | `A, C, A, C, …` | ✅ A and C split the load evenly |

By filtering first and indexing into the healthy list, every healthy backend
gets an equal share while a peer is out. When all backends are healthy the two
strategies are identical (`A, B, C, A, B, C, …`). The `floorMod` guards the
(astronomically unlikely) case of the `int` cursor wrapping past
`Integer.MAX_VALUE` into negative numbers.

This behaviour is pinned down by `BackendPoolTest` (`skipsUnhealthy`,
`roundRobinRotation`, `recoveredBackendReturns`).

---

## Health checking, explained

Implemented in `HealthChecker`. The goal: never send a client request to a
backend that won't answer.

**How it runs.** A single-threaded `ScheduledExecutorService` calls `checkAll()`
every `--health-interval` seconds (first run immediately at startup). The thread
is a **daemon** so it never keeps the JVM alive on its own.

```java
scheduler.scheduleWithFixedDelay(this::checkAll, 0, intervalSeconds, TimeUnit.SECONDS);
```

**How a single probe works.** For each backend, it sends an HTTP `GET` to the
configured `--health-path` using the JDK `HttpClient`, with both a connect
timeout and a request timeout so a hung backend can't stall the checker:

```java
HttpResponse<Void> response = client.send(request, HttpResponse.BodyHandlers.discarding());
return response.statusCode() >= 200 && response.statusCode() < 400;   // healthy?
```

**The health rule.** A backend is **healthy** if the probe returns a 2xx or 3xx
status within the timeout. Anything else marks it **unhealthy**:

- connection refused (process down) → unhealthy
- timeout (process hung) → unhealthy
- `4xx` / `5xx` status → unhealthy

> The challenge text says "status 200". This implementation accepts the slightly
> broader `200–399` range so that a redirecting health endpoint still counts as
> alive. Tighten the comparison in `HealthChecker.probe()` if you want strict
> `== 200`.

**Removal and recovery are automatic.** The checker only ever writes the
`healthy` flag; it never touches the backend *list*. Because `BackendPool.next()`
re-reads those flags on every request:

- the moment a backend is flipped to unhealthy, the next request stops routing to it;
- the moment a later probe flips it back to healthy, it rejoins the rotation.

`setHealthy()` returns whether the value actually changed, so the LB logs each
transition exactly once (`Backend X is now UNHEALTHY` / `… is now HEALTHY`)
rather than spamming on every probe.

---

## HTTP forwarding mechanics

`HttpRequest` is a deliberately minimal HTTP/1.1 parser — a load balancer is
mostly a byte pump, so it only parses what it needs.

**Reading the request (`HttpRequest.read`).**
1. Read the request line (`GET /path HTTP/1.1`).
2. Read header lines until a blank line, capturing `Content-Length` if present.
3. If there's a body, read exactly `Content-Length` bytes.

Returns `null` if the client connected but sent nothing (so the handler can just
close quietly). Body framing supports `Content-Length`; the common cases
(GET/HEAD and small `Content-Length` POSTs) are covered.

**Rewriting the request for the backend (`HttpRequest.toBytesFor`).** Before
forwarding, two things are adjusted:
- the `Host` header is rewritten to point at the chosen backend, and
- `Connection`/`Proxy-Connection` headers are dropped and replaced with
  `Connection: close`.

```
Client sends:               Forwarded to backend localhost:8082:
  GET / HTTP/1.1              GET / HTTP/1.1
  Host: localhost:8080        X-Trace: abc
  Connection: keep-alive      Host: localhost:8082
  X-Trace: abc                Connection: close
```

**Why force `Connection: close`?** It makes response framing trivial. Because we
told the backend to close the socket after responding, the handler can simply
**copy bytes from the backend until end-of-stream** — "until EOF" is exactly
"the whole response", with no need to parse `Content-Length` or decode chunked
encoding on the response side (`ConnectionHandler.copy()`). One request, one
upstream connection.

**Error handling.** If no backend is healthy, the client gets a clean
`503 Service Unavailable`. If the chosen backend can't be reached (refused /
timed out mid-forward), the client gets `502 Bad Gateway`. Errors are logged
server-side with detail; clients get a short, generic message.

---

## Build & run

**Requirements:** JDK 21+ and Maven 3.8+.

```bash
# Compile and run the full test suite
mvn clean test

# Build the runnable jar (target/load-balancer.jar)
mvn clean package

# Run it
java -jar target/load-balancer.jar \
    --port 8080 \
    --backends localhost:8081,localhost:8082 \
    --health-path / \
    --health-interval 10
```

Or run straight from Maven without packaging:

```bash
mvn exec:java -Dexec.args="--backends localhost:8081,localhost:8082"
```

Run with no arguments (or `--help`) to print usage.

---

## Try it yourself (end-to-end walkthrough)

This is the exact sequence used to verify the LB. You need a couple of
backends plus `curl`. Any HTTP server works as a backend; Python's built-in one
is the easiest:

**1. Start two backends** that serve distinguishable content:

```bash
mkdir -p /tmp/be1 /tmp/be2
echo "Response from BACKEND 1" > /tmp/be1/index.html
echo "Response from BACKEND 2" > /tmp/be2/index.html
python3 -m http.server 8081 --directory /tmp/be1 &
python3 -m http.server 8082 --directory /tmp/be2 &
```

**2. Start the load balancer:**

```bash
java -jar target/load-balancer.jar \
    --backends localhost:8081,localhost:8082 --health-interval 2
```

**3. Send requests and watch round-robin distribution:**

```bash
for i in 1 2 3 4; do curl -s localhost:8080; done
```

```
Response from BACKEND 1
Response from BACKEND 2
Response from BACKEND 1
Response from BACKEND 2
```

**4. Kill backend 2 and watch it get removed from rotation.** Within one
health-check interval the LB logs `Backend localhost:8082 is now UNHEALTHY`, and
every subsequent request goes to backend 1:

```bash
# (stop the :8082 server)
for i in 1 2 3 4; do curl -s localhost:8080; done
# → all four say "Response from BACKEND 1"
```

**5. Restart backend 2 and watch it rejoin automatically.** The next successful
probe logs `Backend localhost:8082 is now HEALTHY` and round-robin resumes
across both servers.

**6. Kill both backends** and the LB returns `503 Service Unavailable` once
health checks have marked them all down.

Sample LB log from a real run:

```
[2026-06-19 16:58:12] Load balancer listening on port 8080
[2026-06-19 16:58:12] Backends: [localhost:8081, localhost:8082]
[2026-06-19 16:58:12] Health checks: GET / every 2s
[2026-06-19 16:58:14] /[...]:44310 -> GET / HTTP/1.1
[2026-06-19 16:58:14] /[...]:44310 <- localhost:8081 (209 bytes)
[2026-06-19 16:58:14] /[...]:44324 -> GET / HTTP/1.1
[2026-06-19 16:58:14] /[...]:44324 <- localhost:8082 (209 bytes)
[2026-06-19 16:58:24] [health] Backend localhost:8082 is now UNHEALTHY
[2026-06-19 16:58:48] [health] Backend localhost:8082 is now HEALTHY
```

---

## Configuration reference

| Flag | Default | Description |
|------|---------|-------------|
| `--port <n>` | `8080` | Port the load balancer listens on. |
| `--backends host:port,...` | — | Comma-separated list of backends. |
| `--backend host:port` | — | Add a single backend. Repeatable. |
| `--health-path <path>` | `/` | Path the health check requests. |
| `--health-interval <sec>` | `10` | Seconds between health-check cycles. |
| `--connect-timeout <ms>` | `2000` | Timeout connecting to a backend (forwarding + health). |
| `--health-timeout <ms>` | `2000` | Timeout for a health-check request. |
| `-h`, `--help` | — | Print usage. |

At least one backend (`--backend` or `--backends`) is required; backends may be
written as `host:port`, `http://host:port`, or bare `host` (port 80).

> Listening on port 80 typically requires elevated privileges; the default of
> 8080 avoids that.

---

## Tests

26 tests, run with `mvn test`. They map directly onto the challenge's behaviour:

| Test class | What it proves |
|------------|----------------|
| `BackendTest` | Backend spec parsing, port validation, health-flag transition reporting. |
| `BackendPoolTest` | Round-robin order, skipping unhealthy backends fairly, empty when all down, auto-recovery, `healthyCount`. |
| `ConfigTest` | CLI parsing — defaults, every flag, and rejection of bad/missing input. |
| `HttpRequestTest` | Request-line parsing, `Content-Length` body handling, `Host`/`Connection` rewriting on forward. |
| `HealthCheckerTest` | Against a real in-process server: 200 → healthy, 500 → unhealthy, unreachable → unhealthy → recovers. |
| `LoadBalancerIntegrationTest` | End-to-end over real sockets: round-robin forwarding, response passthrough, and `503` once all backends are down. |

The health and integration tests spin up real `com.sun.net.httpserver.HttpServer`
backends and drive the LB over actual TCP — no mocking of the network — so they
exercise the genuine forwarding and health-check paths.

---

## Design decisions, limitations & next steps

**Deliberate simplifications (in scope for the challenge):**
- **One request per connection** to the backend (`Connection: close`), which
  keeps response framing trivial.
- **Thread-per-connection** rather than async I/O — far easier to read.
- **Request body framing** supports `Content-Length` only, not chunked uploads.

**Known limitations:**
- No HTTP keep-alive to clients (each client request uses a fresh connection).
- No TLS/HTTPS termination (`http` only).
- Health is a simple up/down flag — no "degraded" state, no rolling failure
  threshold (a single failed probe marks a backend down).

**Natural next steps (the "Beyond Step 3" extensions):**
- HTTP keep-alive / connection pooling to backends.
- Pluggable balancing strategies (least-connections, weighted, IP-hash) behind a
  `SelectionStrategy` interface — `BackendPool` already isolates this logic.
- Configurable healthy/unhealthy thresholds (e.g. "down after 3 failures").
- An async/NIO or virtual-threads (`Executors.newVirtualThreadPerTaskExecutor()`)
  rewrite of the worker pool.
- Structured access logs and metrics.
