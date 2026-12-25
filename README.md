# Public warning delivery processor

A Java 17 service that dispatches an alert's pending SMS and email deliveries through a gateway in
parallel, records each outcome in MySQL 8, and answers two reporting queries.

Stack: Spring Boot 3.5 with a small Spring MVC HTTP API, `JdbcTemplate` with HikariCP, Spring
Security (HTTP Basic and method security), Maven, JUnit 5.

## Setup

Requirements: JDK 17+ and MySQL 8.x on `localhost:3306`. Maven does not need to be installed: the
project includes the Maven wrapper (`./mvnw` on macOS and Linux, `mvnw.cmd` on Windows), which
downloads Maven 3.10 on first use. An installed Maven 3.9+ works too; use `mvn` in place of `mvnw`.
The first build needs internet access to download Maven and the libraries.

```sql
-- once, as a MySQL admin user
CREATE DATABASE public_warning CHARACTER SET utf8mb4;
CREATE USER 'warning'@'localhost' IDENTIFIED BY 'warning';
GRANT ALL PRIVILEGES ON public_warning.* TO 'warning'@'localhost';
```

To use another server or account, set `WARNING_DB_URL`, `WARNING_DB_USER` and `WARNING_DB_PASSWORD`.

## Run the tests

```
./mvnw test
```

On Windows the command is `mvnw.cmd test`; see "On Windows" below for the full steps.

The MySQL tests rebuild the tables before every test from `db/schema.sql`, `db/seed.sql` and
`db/reporting-index.sql`, so no manual loading is needed. **They drop and recreate the three tables
in the configured database.** The tests supply their own account passwords.

## Run it by hand

The application has two accounts, `operator` and `viewer`. Their passwords have no default; the
application refuses to start until both are set.

```
mysql -uwarning -pwarning public_warning < db/schema.sql
mysql -uwarning -pwarning public_warning < db/seed.sql
mysql -uwarning -pwarning public_warning < db/reporting-index.sql

export WARNING_OPERATOR_PASSWORD=choose-one WARNING_VIEWER_PASSWORD=choose-another
export WARNING_CLI_USER=operator WARNING_CLI_PASSWORD=choose-one
./mvnw -q spring-boot:run -Dspring-boot.run.arguments=101
```

As `operator` the first run prints `PROCESSED` with 8 attempted, 6 sent, 2 failed, and a second run
prints `NO_WORK`. As `viewer` the summary prints and the dispatch is refused with "Access Denied".

Without an alert ID argument the same command starts the HTTP API on port 8080 (`WARNING_PORT`
changes it) and keeps running until stopped:

```
./mvnw -q spring-boot:run

curl -u viewer:choose-another http://localhost:8080/alerts/101/summary
curl -u operator:choose-one -X POST http://localhost:8080/alerts/101/dispatch
curl -u viewer:choose-another "http://localhost:8080/alerts/101/failures?limit=2&offset=0"
```

| Request | Operation | Answers |
|---|---|---|
| `POST /alerts/{alertId}/dispatch` | `dispatch` | 200 with the `DispatchResult`, also for `BUSY` and `NO_WORK` |
| `GET /alerts/{alertId}/summary` | `summary` | 200 with one object per channel |
| `GET /alerts/{alertId}/failures?limit=&offset=` | `failures` | 200 with one page; defaults are limit 50, offset 0 |

Errors: 400 for invalid input, 401 without valid credentials, 403 for a missing role, 404 for an
unknown alert, 500 with the recorded counts when a dispatch fails unexpectedly, 503 when the
database is unreachable or times out (with the counts if that happens mid-dispatch) or the service
is shutting down. Other database errors stay 500.

## On Windows

A complete path from a new Windows machine to a passing test run. Nothing else needs installing:
Maven and the libraries are downloaded by the project itself on the first run, so the machine needs
internet access for steps 1, 2 and 5.

**1. Install a JDK (17 or newer).**
Download the Windows x64 `.msi` for JDK 17 from https://adoptium.net and run it. In the installer,
switch on both **"Add to PATH"** and **"Set JAVA_HOME variable"**. Any other JDK 17+ distribution
works equally well.

**2. Install MySQL Server 8.x.**
Download the Windows MSI installer for MySQL Community Server from
https://dev.mysql.com/downloads/mysql/ (8.4 is the version this project was verified on) and run
it. During configuration:

- keep the default port **3306**;
- choose a **root password** and remember it;
- let it install MySQL as a **Windows service** that starts automatically.

**3. Put the `mysql` client on the PATH.**
Add MySQL's `bin` folder to the `PATH` environment variable (Start > "Edit the system environment
variables" > Environment Variables > Path > New). The default location is
`C:\Program Files\MySQL\MySQL Server 8.4\bin`.

**4. Check both installs.** Open a **new** Command Prompt, so that it picks up the changed PATH:

```
java -version
mysql --version
```

The first should report version 17 or higher, the second 8.x. If `mysql` is "not recognized",
step 3 was missed. If a later step says it cannot connect to MySQL, open the Services app and
check that the MySQL service is running.

**5. Unzip the project** to a folder with a short path and no special characters, for example
`C:\work\public-warning-delivery`, and open a Command Prompt in that folder:

```
cd C:\work\public-warning-delivery
```

**6. Create the database and its user, once.** Log in as root with the password from step 2:

```
mysql -uroot -p
```

At the `mysql>` prompt, paste these three lines, then type `exit`:

```sql
CREATE DATABASE public_warning CHARACTER SET utf8mb4;
CREATE USER 'warning'@'localhost' IDENTIFIED BY 'warning';
GRANT ALL PRIVILEGES ON public_warning.* TO 'warning'@'localhost';
```

**7. Run the tests.**

In Command Prompt:

```
mvnw.cmd test
```

In PowerShell (it only runs a program from the current folder when the name starts with `.\`):

```
.\mvnw.cmd test
```

The first run takes a few minutes while Maven and the libraries download. It should end with
`BUILD SUCCESS` and 219 tests run, 0 failures. The tests create the tables themselves; they drop and
recreate `alerts`, `recipients` and `deliveries` in `public_warning` on every run.

**8. Optional: run one dispatch by hand.**

In **Command Prompt** (`cmd.exe`):

```
mysql -uwarning -pwarning public_warning < db\schema.sql
mysql -uwarning -pwarning public_warning < db\seed.sql
mysql -uwarning -pwarning public_warning < db\reporting-index.sql

set WARNING_OPERATOR_PASSWORD=choose-one
set WARNING_VIEWER_PASSWORD=choose-another
set WARNING_CLI_USER=operator
set WARNING_CLI_PASSWORD=choose-one
mvnw.cmd -q spring-boot:run -Dspring-boot.run.arguments=101
```

Or in **PowerShell**, which has no `<` redirection and needs the `-D` argument quoted:

```
mysql -uwarning -pwarning public_warning -e "source db/schema.sql"
mysql -uwarning -pwarning public_warning -e "source db/seed.sql"
mysql -uwarning -pwarning public_warning -e "source db/reporting-index.sql"

$env:WARNING_OPERATOR_PASSWORD = "choose-one"
$env:WARNING_VIEWER_PASSWORD = "choose-another"
$env:WARNING_CLI_USER = "operator"
$env:WARNING_CLI_PASSWORD = "choose-one"
.\mvnw.cmd -q spring-boot:run "-Dspring-boot.run.arguments=101"
```

The first run prints `PROCESSED` with 8 attempted, 6 sent, 2 failed; a second run prints `NO_WORK`.

**If something goes wrong**

| Message | Cause and fix |
|---|---|
| `JAVA_HOME not found` or `'java' is not recognized` | The JDK is not on the PATH. Repeat step 1 with both options on, then open a new Command Prompt |
| `'mysql' is not recognized` | Step 3 |
| `Access denied for user 'warning'@'localhost'` | Step 6 was not run, or was run with a different password |
| `Communications link failure` or `Connection refused` | MySQL is not running, or is not on port 3306 |
| `No password configured: set WARNING_OPERATOR_PASSWORD` | Only when running by hand: set the four variables in step 8 in the same window |
| The download in step 7 fails | No internet access, or a company proxy; Maven needs to reach `repo.maven.apache.org` |

To use a different MySQL server or account, set `WARNING_DB_URL`, `WARNING_DB_USER` and
`WARNING_DB_PASSWORD` in the same window before running.

## Where things are

| Path | Contents |
|---|---|
| `src/main/java/warning/service/DeliveryService.java` | The three operations, worker pool, per-alert guard |
| `src/main/java/warning/service/DeliveryOperations.java` | The service interface with the `@PreAuthorize` rules |
| `src/main/java/warning/dao/JdbcDeliveryDao.java` | All SQL and row mapping |
| `src/main/java/warning/dao/CachingDeliveryDao.java` | Cache of known alert IDs in front of the DAO |
| `src/main/java/warning/dao/DeliveryOutcome.java` | The three gateway results and how each is stored |
| `src/main/java/warning/dto/` | Immutable request and response records |
| `src/main/java/warning/validation/Constraints.java` | Runs the constraint annotations declared on a record |
| `src/main/java/warning/gateway/` | Gateway interface and simulator |
| `src/main/java/warning/config/DeliveryConfig.java` | Bean wiring for gateway, cache, DAOs and the service |
| `src/main/java/warning/config/DispatchProperties.java`, `AlertCacheProperties.java` | Typed, validated `warning.dispatch.*` and `warning.cache.known-alerts.*` settings |
| `src/main/java/warning/security/SecurityConfig.java` | Accounts, password hashing, method security |
| `src/main/java/warning/security/HttpSecurityConfig.java` | HTTP Basic sign-in for the API |
| `src/main/java/warning/web/DeliveryController.java` | The three HTTP endpoints |
| `src/main/java/warning/web/ApiExceptionHandler.java` | Exception to HTTP status mapping |
| `src/main/java/warning/DispatchRunner.java` | Command-line runner |
| `docs/Java-Assignment.pdf` | The assignment brief |
| `docs/TEST-REPORT.md` | Test results and the concurrency coverage in detail |
| `docs/test-cases.html` | The same test cases as an interactive page; open it in any browser, no internet needed |
| `docs/TEST-CASES.md` | Every test case: functionality, purpose and result |
| `docs/WALKTHROUGH.md` | Guided tour of the code and the concepts behind it |
| `db/queries.sql` | The parameterised SQL in one file for review |
| `db/reporting-index.sql`, `db/EXPLAIN.md` | The pagination index, the summary index and the interpreted `EXPLAIN` output |
| `src/test/java/warning/service/DispatchConcurrencyTest.java` | Threading tests (no Spring, no database) |
| `src/test/java/warning/service/DispatchRaceTest.java` | Simultaneous clicks, and a second click at each stage of a run (no Spring, no database) |
| `src/test/java/warning/service/DispatchLoadTest.java` | Large batches, many callers and a long series of runs (no Spring, no database) |
| `src/test/java/warning/mysql/MySqlConcurrencyTest.java` | Connections, row locks, competing writers, two instances, a killed process and a large batch against MySQL |
| `src/test/java/warning/mysql/MySqlDispatchTest.java` | DAO and dispatch tests against MySQL |
| `src/test/java/warning/security/SecurityIntegrationTest.java` | Authentication and authorisation tests |
| `src/test/java/warning/web/DeliveryControllerTest.java` | HTTP API tests through MockMvc against MySQL |
| `src/test/java/warning/web/DeliveryControllerFaultTest.java` | HTTP API tests for a failed dispatch (500) and an overlapping one (`BUSY`) |
| `src/test/java/warning/web/ServiceUnavailableTest.java` | HTTP 503 tests: closed service and database outage (no Spring, no database) |

## Starter pack

I did not have the starter pack files, so `db/schema.sql`, `db/seed.sql`, the two classes in
`warning.gateway` and `src/test/resources/expected-101.json` are stand-ins written from the brief.
They reproduce every number the brief states (alert 101: 8 pending, 1 SMS sent, 1 email failed; 6 sent
and 2 failed after dispatch; alert 102 with one earlier failure; alert 103 empty). If the real files
differ, the places to adjust are the SQL constants in `JdbcDeliveryDao`, the gateway call in
`DeliveryService.attempt`, and the seed-specific IDs and names in the MySQL tests.

## Design

**Layers.** `DeliveryService` is a plain Java class with no Spring annotations; it is built by a
`@Bean` method and can be constructed directly in tests. Spring supplies the connection pool,
`JdbcTemplate`, transaction manager, security proxy and lifecycle (it calls `close()` on shutdown,
before the pool is closed).

**Bounded work.** One fixed thread pool, sized by `warning.dispatch.max-concurrent-calls`
(default 4), is shared by every alert. Each pending delivery is one task, so at most that many
gateway calls overlap in total, and a second alert's tasks run as soon as a worker is free.

**Per-alert guard.** A concurrent set of active alert IDs. `add` failing means another dispatch is
running, and `BUSY` is returned without waiting. The pending rows are loaded *after* taking the guard,
and the guard is removed in a `finally` only after every submitted task has completed, so two runs can
never hold the same pending row.

**One gateway call per delivery, no connection held.** A worker calls the gateway first and only
then borrows a connection to record the outcome in its own short transaction. `false` is stored as
`FAILED/REJECTED`, `IOException` as `FAILED/IO_ERROR`, `true` as `SENT` with a NULL error code.
These three cases are the `DeliveryOutcome` enum, which carries the status and error code together,
so the DAO cannot be handed a pair that does not belong together. There are no retries.

**Recording an outcome.** `UPDATE ... SET status, error_code, attempt_count = attempt_count + 1
WHERE id = ? AND status = 'PENDING'`, run inside a `TransactionTemplate`. If the update count is not
exactly 1 an exception is thrown inside the transaction, which rolls it back, so a non-pending row is
never overwritten. The transaction is programmatic, not `@Transactional`, so its boundary is visible
in the DAO and does not depend on a proxy.

**Failures.** A rejection or `IOException` is a normal outcome and the batch continues. Anything else
(a database error, a runtime exception from the gateway) is collected; the caller still waits for all
other tasks, and then gets a `DispatchFailedException` carrying the cause and the counts that were
recorded. Completed writes stay; the affected row stays `PENDING`.

**Interruption policy.** Interrupting the thread that called `dispatch` does not cancel the batch.
The caller keeps waiting until every task has finished, then the interrupt flag is restored and the
normal result is returned. Reason: a gateway call that has been made but not recorded would be sent a
second time by the next run, which is exactly the duplicate the exercise is about; and the guard may
not be released while tasks are running.

**Shutdown.** `close()` stops new work, lets running and queued deliveries finish, and waits up to
`warning.dispatch.shutdown-timeout` (30 s by default). Past the timeout it interrupts the workers and
cancels queued tasks so that no caller is left waiting. An interrupted gateway call surfaces as
`InterruptedIOException`, which is treated as a cancelled call, not as a delivery failure, so the row
stays `PENDING`. Operations on a closed service throw `ServiceClosedException`, an `IllegalStateException`.

**Security.** Authorisation is applied to the service itself, not to URLs, so every caller passes
the same check. The HTTP layer only authenticates: each request carries HTTP Basic credentials, with
no session.
`DeliveryOperations` carries `@PreAuthorize` rules: `dispatch` needs the `OPERATOR` role, the two
reports need `OPERATOR` or `VIEWER`. Spring wraps the service in a JDK proxy that checks the caller's
`SecurityContext` before the method runs, so a refused call makes no query and no gateway call. The
check happens on the calling thread; worker threads need no security context. Two in-memory accounts
are authenticated through an `AuthenticationManager`, and only BCrypt hashes of their passwords are
kept.

**Validation and errors.** Each rule is declared once, as a Bean Validation constraint on the record
component it applies to (`@Positive long alertId`, `@Range(min = 1, max = 50) int limit`,
`@NotNull`, and `@AssertTrue` methods for rules that span fields such as `attempted = sent + failed`).
Every record ends its constructor with `Constraints.check(this)`, which runs Hibernate Validator
and throws `IllegalArgumentException` naming the field, the rule and the value. So the rules are
readable as annotations, yet an invalid object still cannot exist and invalid input never reaches
the DAO, whether the caller is the controller, the runner or a plain unit test. The same applies to
the internal `PendingDelivery` and to the two settings records. A valid ID with no alert row throws
`AlertNotFoundException`. An alert with no deliveries returns `NO_WORK` and empty lists.

**Caching.** `CachingDeliveryDao` wraps the JDBC DAO and remembers which alert IDs exist. Every
operation starts with that check, and the application never deletes an alert, so a "yes" is safe to
keep. A "no" is not cached, because the alert may be created later. The decorator stores its entries
in a Spring `Cache`; `DeliveryConfig` supplies a Caffeine one that holds 10,000 IDs, evicts the
entries least likely to be used again when full, and expires an entry after 10 minutes so an alert removed outside
the application is not remembered for ever. Both limits are `warning.cache.known-alerts.*` settings.

**Configuration.** The dispatch and cache settings are bound to two `@ConfigurationProperties`
records that check their values in the constructor, so a worker limit of 0 stops the application
at startup with the setting named in the message (`maxConcurrentCalls must be at least 1, got 0`).

**DTOs.** Java records, mapped column by column in the DAO with explicit `RowMapper`s.
`FailedDelivery` carries only delivery ID, display name, channel and error code. The row model used
by workers (`PendingDelivery`, which holds the destination and message) lives in the `dao` package
and is never returned from the service.

## Concepts and where they appear

| Concept | Where | Notes |
|---|---|---|
| Spring Security | `SecurityConfig`, `DeliveryOperations` | Method security with `@PreAuthorize`, two roles, `AuthenticationManager` with BCrypt-hashed in-memory accounts. See Design. |
| Transactions | `JdbcDeliveryDao.recordOutcome` | One short `TransactionTemplate` transaction per outcome: update, verify one row changed, commit or roll back. Reads use single-statement autocommit. No transaction spans a gateway call. |
| Locking | `DeliveryService.activeAlerts`; `RECORD_OUTCOME_SQL` | Three levels: an in-memory try-lock per alert (the `BUSY` guard); an optimistic check in SQL (`WHERE status = 'PENDING'` plus the row-count test, so a row is never overwritten); and the InnoDB row lock the `UPDATE` holds until commit. No `SELECT ... FOR UPDATE`, because it would hold a lock and a connection across the gateway call. |
| DB indexing | `db/reporting-index.sql`, `db/EXPLAIN.md` | `(alert_id, status, id)`: equality columns first, sort column last, so paging needs no filesort; it also serves the pending load. `(alert_id, channel, status)` covers the summary, removing the row lookups, temporary table and filesort. Plans for all three queries are measured on 200,000 rows. |
| Caching | `CachingDeliveryDao`, `DeliveryConfig.knownAlertsCache` | Positive alert-existence answers only, in a Spring `Cache` backed by Caffeine with a size limit, eviction and expiry; see Design. |
| Spring | `config`, `security` | Constructor injection throughout, no field injection. `@ConfigurationProperties` records for settings. `JdbcTemplate` and `TransactionTemplate` for data access. The cache abstraction for the alert cache. Method security through an interface proxy. Lifecycle: the service's `close()` is the bean's destroy method. The service, DAOs and DTOs carry no Spring annotations and are built by `@Bean` methods. |
| Design patterns | throughout | DAO (`DeliveryDao`), DTO (records), Decorator (`CachingDeliveryDao`), Proxy (the security proxy around `DeliveryOperations`), Template method (`JdbcTemplate`, `TransactionTemplate`), Strategy with constructor injection (`DeliveryGateway`, `DeliveryDao`, the `Cache` store), static factories (`DispatchResult.busy/noWork/processed`), an enum that carries its own data (`DeliveryOutcome`), thread pool with a custom `ThreadFactory`. |
| SOLID | throughout | Single responsibility: service coordinates, DAO owns SQL, DTOs validate, cache policy lives in configuration, security lives in its own configuration. Open/closed: caching and security were added as wrappers with no change to the dispatch logic, and the cache store can be swapped without touching the decorator. Liskov: the in-memory, JDBC and caching DAOs are interchangeable in the tests. Interface segregation: the gateway is one method; `DeliveryDao` and `DeliveryOperations` each keep reads and writes in one interface, which is a deliberate choice for three operations (see Trade-offs). Dependency inversion: the service depends on the `DeliveryDao` and `DeliveryGateway` interfaces, the decorator on Spring's `Cache` interface, and callers on `DeliveryOperations`. |
| CAP theorem | design choice, not code | One JVM and one MySQL node have no partition to tolerate, so CAP does not constrain this build. The behaviour is deliberately consistency-first: an overlapping dispatch is refused with `BUSY` and a doubtful write fails loudly, never a duplicate send. The one place that accepts staleness is the alert cache, and it is bounded: only "exists" is cached, for at most 10 minutes. Run as several instances it would have to stay CP, with the guard moved into MySQL (a claim column or `SKIP LOCKED`), and a caller cut off from the database would get an error, not a best-effort send. |

## Trade-offs

- **An HTTP API and security beyond the brief.** The brief requires neither. A thin controller
  exposes the three operations; it only maps URL values to the DTOs and exceptions to status codes.
  The roles stay on the service, so the controller, the runner and the tests pass the same check.
  HTTP Basic without a session was chosen for simplicity: it costs a BCrypt check per request and
  needs HTTPS in front of it on a real network.
- **A dispatch over HTTP is synchronous.** The request stays open until the batch has finished, as
  the brief's operations are synchronous. `BUSY` and `NO_WORK` answer 200 because they are results,
  not errors.
- **Interface proxy.** `spring.aop.proxy-target-class=false` makes Spring proxy the service through
  `DeliveryOperations`, so `DeliveryService` can stay `final`. Code must inject the interface, not
  the class.
- **Existence check before the guard.** `dispatch` confirms the alert exists before it tests the
  guard. With the cache this costs no query for an alert seen before, so `BUSY` is answered from
  memory. Doing it the other way round would let two simultaneous calls for an unknown ID return
  `BUSY` for one of them instead of "not found".
- **Only alert existence is cached.** Counts and failure lists change while a dispatch runs, so
  caching them would show stale numbers; they are always read from MySQL.
- **FIFO queue, no fairness between alerts.** A large batch queued first is served before a later
  alert's tasks. Spare workers are shared, but there is no per-alert quota.
- **Remaining tasks still run after an unexpected failure.** Deliveries are independent, so one
  failed write does not cancel the rest. If the database is down, each remaining task fails in turn.
- **Guard is in-memory.** It protects one JVM with one shared service instance, as the brief states.
  Several instances would need a database-side claim (for example `SELECT ... FOR UPDATE SKIP LOCKED`
  or a claimed-by column).
- **One interface for reads and writes.** `DeliveryOperations` and `DeliveryDao` are not split into
  a reporting half and a dispatch half. With three operations the split would add two interfaces
  and no caller that needs only one of them; the roles already separate who may read and who may
  dispatch.
- **Summary index costs a write.** `(alert_id, channel, status)` makes the summary an index-only
  read, but each recorded outcome now updates two secondary index entries. It is in the same file
  as the pagination index and can be dropped on its own.
- **All pending rows are loaded at once.** One query, one list, one task per row. That fits the
  brief's preloaded batches; an alert with millions of pending rows would need the load and the
  submission done in chunks.
- **A pending row without a destination stops the alert's dispatch.** The load fails with a data
  error before any gateway call, so nothing is sent for that alert until the row is corrected. It
  is treated as corrupt data, not as a delivery failure, because the brief defines only two error
  codes.
- **Constraints are checked in the constructor, not by the framework.** The usual Spring route is
  `@Valid` on a controller parameter, which validates only requests that arrive over HTTP. Here
  each record validates itself, so the service is protected for every caller. The cost is one
  reflective validation per object created, including each pending row loaded for a dispatch.
- **One violation is reported, not all.** When several fields are wrong the message names the
  first in declaration order, which keeps the error body of the HTTP API to one sentence.
- **Limit/offset paging.** Deep offsets still walk the skipped index entries; keyset paging would
  avoid that but is not what the brief asks for.
- **`channel` and `status` are `VARCHAR` with `CHECK` constraints**, not `ENUM`, so that
  `ORDER BY channel` is alphabetical (an `ENUM` sorts by declaration order).

## Gaps

- No crash recovery (out of scope): if the JVM dies between a gateway call and its write, that row
  stays `PENDING` and the next run sends it again.
- The same window exists when a write fails after a successful gateway call: the row stays `PENDING`
  and a later dispatch will call the gateway for it again. There is no idempotency key to prevent it.
- The stand-in starter files described above.
- Accounts are two fixed in-memory users configured by environment variable; there is no user
  store, password rotation, lockout or audit log of who dispatched what.
- The command-line runner prints one line for a refused sign-in, a missing role, an unknown alert or
  a bad argument, but still exits with status 0.
- The HTTP API is plain HTTP with Basic credentials; there is no HTTPS, token or rate limit.
- Tests need a running MySQL; there is no Testcontainers setup.

## How it was verified

- `./mvnw test` (`mvnw.cmd test` on Windows): 219 test runs, all passing (110 tests; the race tests
  repeat 5 to 50 times). Full report: `docs/TEST-REPORT.md`.
  - Concurrency (in-memory DAO, held gateway, latches and bounded waits, no sleeps for coordination):
    overlap reaches the limit and never exceeds it, for limits 4 and 2; a second dispatch returns
    `BUSY` while a call is held open; every delivery ID is called exactly once; `NO_WORK` makes no
    gateway calls; the limit is shared across alerts and spare workers serve another alert; a failed
    write reaches the caller only after all tasks finish and the guard is held until then; caller
    interruption; both shutdown paths.
  - Races (`DispatchRaceTest`): 32 simultaneous clicks give one run and 31 `BUSY`; a click while rows
    are loading or a result is being written is `BUSY`; ten alerts clicked twice at once stay
    separate; a failed load frees the alert; closing during a rush loses and repeats nothing.
  - Races in MySQL (`MySqlConcurrencyTest`): no connection is in use while gateway calls are open; of
    eight writers on one row exactly one wins; a run waiting for a row lock stays `BUSY` while
    reports still answer; after a killed process only unsaved deliveries are sent again; with two
    instances each row is still written once, although both send.
  - Load (`DispatchLoadTest` and MySQL): 5,000 deliveries under 200 simultaneous clicks, 2,000 under 50
    in MySQL, and 2,000 consecutive runs.
  - MySQL: alert 101 before and after two runs against `expected-101.json`; persisted status, error
    code and attempt count per row; both failure codes; both pages of size 2 and an empty third page;
    destination matches channel; invalid page, unknown alert, empty alert; alerts 101 and 102 stay
    separate; `BUSY` against the real database.
  - Security (full Spring context and MySQL): unauthenticated callers are rejected on all three
    operations with nothing written; a viewer can read but not dispatch; an operator can do both; an
    unrelated role is denied; both accounts authenticate with the right role; a wrong password or
    unknown user is rejected; stored passwords are BCrypt hashes.
  - HTTP (MockMvc, full Spring context and MySQL): alert 101 before and after two runs returns
    exactly the JSON in `expected-101.json`; paging by `limit` and `offset`; 401 without valid
    credentials; 403 for a viewer's dispatch with nothing written; 400 for invalid input; 404 for an
    unknown alert and 200 for an empty one; 405 for a `GET` on the dispatch address. Edge cases:
    alert IDs and page values at and past their limits, non-numeric values, unknown addresses, other
    HTTP methods, malformed and mismatched credentials, no session or cookie, an ignored request body.
  - HTTP failures (a swappable gateway in the Spring context): an unexpected worker failure answers
    500 with the recorded counts and without the cause, keeps the completed writes, leaves the failed
    row `PENDING` and the alert not `BUSY`; a retry sends only the leftover delivery; an overlapping
    dispatch answers 200 `BUSY` while the reports still answer.
  - HTTP 503 (real controller, handler and service; the real JDBC DAO pointed at a closed port): a
    closed service and an unreachable database each answer 503 on all three operations; the body
    carries no connection details; invalid input is still 400; a database lost while saving outcomes
    answers 503 with the counts and keeps the other outcomes; a timeout is 503; a non-outage database
    error is not.
  - Cache: a known alert is looked up once, an unknown one is never cached, a full cache evicts and
    stays within its limit, an expired entry is looked up again (fake clock, no sleeping).
  - Settings: a worker limit below 1 and negative cache settings are rejected.
- The command-line runner against a freshly seeded database: `operator` gets `PROCESSED 8/6/2` then
  `NO_WORK`; `viewer` is denied the dispatch; a wrong password, an unknown alert and a non-numeric
  argument each print one line; with no account passwords set the application does not start.
- The packaged jar started as a server against a freshly seeded database, called with `curl`: 401
  without credentials, the summary as `viewer`, 403 for a viewer's dispatch, `PROCESSED 8/6/2` then
  `NO_WORK` as `operator`, a page of two failures, 400 for `limit=99`, 404 for alert 999. Started
  with an alert ID, the same jar ran one dispatch without a web server and exited. Started with a
  database URL where nothing listens, a report and a dispatch each answered 503 in about a second.
- `EXPLAIN` and `EXPLAIN ANALYZE` on MySQL 8.4.13, on the seed data and on 200,000 synthetic rows,
  for failure paging, the channel summary and the pending load (`db/EXPLAIN.md`).

## AI assistance

This solution was written with an AI coding assistant (Claude Code), which produced the code, tests,
SQL and this README from the brief. Verification of that output:

- Every expected number in the brief was turned into an automated assertion, and the suite was run
  against a real MySQL 8.4 server, not assumed.
- The `EXPLAIN` output in `db/EXPLAIN.md` is pasted from actual runs, and the script to reproduce
  the at-volume comparison is included.
- TODO before submitting (author): read every class, re-run `./mvnw test` yourself, and replace this
  line with what you personally reviewed, changed or rejected.
