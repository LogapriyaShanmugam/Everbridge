# Project walkthrough

A guided tour of the public warning delivery processor, written so that someone new to backend
work can follow it. Every concept is introduced from zero, one at a time, in the order you need
it. Each one follows the same five steps:

1. **In plain words**: what the idea is.
2. **Picture it**: an everyday comparison.
3. **Smallest example**: a few lines that show it.
4. **In this project**: the exact class or file where it is used, and why.
5. **Under the hood**: the technical detail behind it: what the JDK, MySQL or Spring actually does.
   On a first read you can skip these and come back.

What you need before starting: basic Java (classes, methods, `if`, loops, lists) and basic SQL
(`SELECT`, `WHERE`, `JOIN`). Nothing else is assumed.

How to read it: Parts 1 to 3 in order, with [`DeliveryService.java`](../src/main/java/warning/service/DeliveryService.java) open beside you. After that,
each part stands on its own. Every part ends with "Check yourself" questions and their answers.

Links and diagrams: every project class name is a link; click it to open that source file. The
diagrams are written in Mermaid, which GitHub, GitLab and VS Code render directly. In IntelliJ
IDEA, enable Mermaid under Settings > Languages & Frameworks > Markdown.

Companion files: [`README.md`](../README.md) (setup, trade-offs, gaps), [`docs/Java-Assignment.pdf`](Java-Assignment.pdf) (the brief),
[`db/EXPLAIN.md`](../db/EXPLAIN.md) (query plans).

| Part | Topic | Concepts taught |
|---|---|---|
| 1 | The project in plain words | the problem, the rules, the data, the layers |
| 2 | Java building blocks | interface, record, immutability, enum, exceptions, dependency injection |
| 3 | Threads | thread, race condition, thread pool, future, atomic operation, try-lock, interruption, shutdown |
| 4 | The database | connection, pool, DAO, parameterised SQL, row mapping, transaction, locking |
| 5 | Indexes | index, composite index, column order, EXPLAIN, covering index |
| 6 | DTOs and validation | DTO, fail-fast validation, mapping |
| 7 | Caching | cache, invalidation, eviction, TTL, decorator |
| 8 | Spring | container, bean, configuration, typed settings, proxy, controller, status code |
| 9 | Security | authentication, authorisation, hashing, method security, HTTP Basic |
| 10 | Big ideas | design patterns, SOLID, CAP theorem |
| 11 | Tests | fake, latch, semaphore, bounded wait |
| 12 | Running it, gaps, glossary | |

---

# Part 1. The project in plain words

## 1.1 The story

A city wants to warn people about a flood. An operator presses **Dispatch**, and the system sends
the warning to every recipient by SMS and by email.

Now the awkward moment: while the first run is still sending, a colleague presses **Dispatch**
again. If the program is careless, everyone gets the warning twice. The whole assignment is about
doing the sending **fast (in parallel)** and **safely (never twice)**.

## 1.2 Words used everywhere in this project

| Word | Meaning |
|---|---|
| Alert | One warning, for example "Flood drill". Has an ID such as 101 |
| Recipient | A person, with a phone number and an email address |
| Channel | How the message travels: `SMS` or `EMAIL` |
| Delivery | One recipient on one channel for one alert. If Asha gets an SMS and an email, that is two deliveries |
| Status | Where a delivery stands: `PENDING` (not tried yet), `SENT`, or `FAILED` |
| Gateway | The outside system that actually sends the message. Here it is a simulator, not a real SMS provider |
| Dispatch | "Send all pending deliveries of this alert now" |

## 1.3 The three operations

| Operation | In plain words | Returns |
|---|---|---|
| [`dispatch(DispatchRequest)`](../src/main/java/warning/dto/DispatchRequest.java) | Send everything that is still pending for one alert | `PROCESSED`, `BUSY` or `NO_WORK`, plus counts |
| `summary(alertId)` | How many deliveries per channel, and in which status? | one row per channel |
| [`failures(FailurePage)`](../src/main/java/warning/dto/FailurePage.java) | Show me the failed ones, a page at a time | up to 50 rows |

The three answers `dispatch` can give:

| Answer | Meaning |
|---|---|
| `PROCESSED` | There was work and I tried all of it (even if some or all failed) |
| `BUSY` | Someone else is dispatching this alert right now; I did nothing |
| `NO_WORK` | Nothing was pending; I did nothing |

The operations can be reached in two ways: over HTTP (8.5), or from Java code in the same
program, which is what the command-line runner and most tests do.

## 1.4 The rules from the brief

1. At most **4** gateway calls may run at the same moment, counted across **all** alerts.
2. A second dispatch of the same alert must return `BUSY` **immediately**, without waiting.
3. No database connection may be held while a gateway call is in progress.
4. If the gateway says "no" or has a network error, that delivery is `FAILED` and the rest
   continue. Never retry automatically.
5. If something truly unexpected happens (database down, a bug), the caller must be told, but only
   after all other deliveries have finished. Results already saved stay saved.

## 1.5 How the simulator behaves

The gateway is fake. It decides by the last digit of the delivery ID:

| Delivery ID ends in | Simulator does | We store status | We store error code |
|---|---|---|---|
| 5 | returns `false` ("rejected") | `FAILED` | `REJECTED` |
| 7 | throws `IOException` ("network broke") | `FAILED` | `IO_ERROR` |
| anything else | returns `true` | `SENT` | nothing (SQL `NULL`) |

## 1.6 The data

Three tables ([`db/schema.sql`](../db/schema.sql)):

```
alerts      (id, title, message)
recipients  (id, display_name, phone, email)
deliveries  (id, alert_id, recipient_id, channel, status, error_code, attempt_count)
```

```mermaid
erDiagram
    ALERTS ||--o{ DELIVERIES : "has"
    RECIPIENTS ||--o{ DELIVERIES : "receives"
    ALERTS {
        bigint id PK
        varchar title
        varchar message
    }
    RECIPIENTS {
        bigint id PK
        varchar display_name
        varchar phone
        varchar email
    }
    DELIVERIES {
        bigint id PK
        bigint alert_id FK
        bigint recipient_id FK
        varchar channel
        varchar status
        varchar error_code
        int attempt_count
    }
```

Read `deliveries` as: "delivery 1003 belongs to alert 101, goes to recipient 2, by SMS, and is
PENDING". The phone number is not on the delivery row; it is looked up from the recipient.

The life of one delivery row. It starts `PENDING` and is decided exactly once:

```mermaid
stateDiagram-v2
    [*] --> PENDING
    PENDING --> SENT : gateway returned true
    PENDING --> FAILED : gateway returned false, stored as REJECTED
    PENDING --> FAILED : gateway threw IOException, stored as IO_ERROR
    PENDING --> PENDING : unexpected error or cancelled call
    SENT --> [*]
    FAILED --> [*]
```

The practice data ([`db/seed.sql`](../db/seed.sql)):

| Alert | Deliveries | Before any dispatch |
|---|---|---|
| 101 "Flood drill" | 1001 to 1010 | 8 `PENDING`, 1 already `SENT`, 1 already `FAILED` |
| 102 "Heat advisory" | 2001 to 2007 | 6 `PENDING`, 1 already `FAILED` |
| 103 "Road closure" | none | the alert exists but has no deliveries |

Work it out yourself for alert 101. The pending IDs are 1003 to 1010. Which fail?

- 1005 ends in 5: `FAILED / REJECTED`
- 1007 ends in 7: `FAILED / IO_ERROR`
- the other six: `SENT`

So the first dispatch answers `PROCESSED`, attempted 8, sent 6, failed 2. Add the two older rows
and the report afterwards reads 10 total, 7 sent, 3 failed, 0 pending. These are exactly the
numbers in the brief, and the tests check them.

Two special cases to remember:

- Alert **103** exists but is empty: `dispatch` gives `NO_WORK`, reports are empty lists.
- Alert **999** does not exist: every operation throws [`AlertNotFoundException`](../src/main/java/warning/service/AlertNotFoundException.java).

**Under the hood.** The schema enforces its own rules, independent of the Java code:

| Constraint | On | Guarantees |
|---|---|---|
| `PRIMARY KEY (id)` | all three tables | each row is unique, and InnoDB stores the table sorted by it |
| `FOREIGN KEY` | `deliveries.alert_id`, `deliveries.recipient_id` | a delivery cannot point at an alert or recipient that does not exist |
| `UNIQUE (alert_id, recipient_id, channel)` | `deliveries` | the same person cannot have two SMS deliveries for one alert |
| `CHECK (status IN (...))`, `CHECK (channel IN (...))` | `deliveries` | no value outside the allowed lists (MySQL enforces `CHECK` from version 8.0.16) |
| `NOT NULL DEFAULT 'PENDING'`, `DEFAULT 0` | `status`, `attempt_count` | a new delivery starts pending with no attempts |

`channel` and `status` are `VARCHAR` with a `CHECK`, not MySQL `ENUM`. An `ENUM` column sorts by
the position of the value in its declaration, not alphabetically, and the summary must be "sorted
by channel ascending".

## 1.7 The layers

A backend program is usually split into layers, each with one job. A request goes down through
them and the answer comes back up.

```mermaid
flowchart TD
    client["HTTP client: curl or another program"]
    filter["Security filter chain: checks username and password"]
    controller["DeliveryController: URL in, JSON out"]
    caller["In-process caller: a test or DispatchRunner"]
    proxy["Security proxy: checks the caller's role"]
    service["DeliveryService: coordinator, guard, worker pool"]
    gateway["DeliveryGateway: sends one message"]
    cache["CachingDeliveryDao: remembers known alerts"]
    jdbc["JdbcDeliveryDao: all SQL and row mapping"]
    db[("MySQL 8")]
    client -->|"HTTP"| filter
    filter --> controller
    controller -->|"DeliveryOperations"| proxy
    caller -->|"DeliveryOperations"| proxy
    proxy --> service
    service -->|"send"| gateway
    service -->|"DeliveryDao"| cache
    cache --> jdbc
    jdbc -->|"HikariCP connection"| db
```

**Picture it:** a restaurant. The waiter (service) takes your order and coordinates. The cook
(gateway) does the actual cooking. The storekeeper (DAO) is the only one allowed in the store room
(database). The waiter never walks into the store room, and the storekeeper never talks to
customers. If you change the store room layout, only the storekeeper has to relearn it. The
controller is the person at the door who takes orders from people outside the building and passes
them to the waiter, word for word.

Where each piece lives, under `src/main/java/warning`:

| Folder | Job |
|---|---|
| `dto` | the request and response objects |
| `service` | the coordinator and its interface |
| `dao` | all SQL |
| `gateway` | the sender |
| `config` | wiring: which object is given to which |
| `security` | accounts, roles and HTTP sign-in |
| `web` | the HTTP endpoints and the error answers |

### Check yourself

1. Asha is to be warned by SMS and email for alert 101. How many delivery rows is that?
2. Alert 102 has pending IDs 2002 to 2007. What does its first dispatch return?
3. What is the difference between `NO_WORK` and `BUSY`?

Answers: (1) Two. (2) 2005 is rejected and 2007 throws, so `PROCESSED`, attempted 6, sent 4,
failed 2. (3) `NO_WORK`: nothing was pending. `BUSY`: another dispatch of the same alert is running.

---

# Part 2. Java building blocks used in this project

These six ideas appear in almost every file. Learn them once here.

## 2.1 Interface and implementation

**In plain words.** An interface is a list of method names with no code: a promise of *what* can be
done. A class that `implements` it supplies the *how*.

**Picture it.** A wall socket. Your charger only cares that the socket has the right shape. Whether
the electricity comes from coal, sun or a generator is hidden behind the wall, and can be changed
without touching your charger.

**Smallest example.**

```java
interface Greeter { String greet(String name); }

class EnglishGreeter implements Greeter {
    public String greet(String name) { return "Hello " + name; }
}
class TamilGreeter implements Greeter {
    public String greet(String name) { return "Vanakkam " + name; }
}

Greeter g = new TamilGreeter();   // the variable's type is the interface
g.greet("Asha");
```

**In this project.**

| Interface (what) | Implementations (how) |
|---|---|
| [`DeliveryGateway`](../src/main/java/warning/gateway/DeliveryGateway.java) | [`SimulatedGateway`](../src/main/java/warning/gateway/SimulatedGateway.java) (real run), [`ControlledGateway`](../src/test/java/warning/support/ControlledGateway.java) (tests) |
| [`DeliveryDao`](../src/main/java/warning/dao/DeliveryDao.java) | [`JdbcDeliveryDao`](../src/main/java/warning/dao/JdbcDeliveryDao.java) (MySQL), [`CachingDeliveryDao`](../src/main/java/warning/dao/CachingDeliveryDao.java) (adds a cache), [`InMemoryDeliveryDao`](../src/test/java/warning/support/InMemoryDeliveryDao.java) (tests) |
| [`DeliveryOperations`](../src/main/java/warning/service/DeliveryOperations.java) | [`DeliveryService`](../src/main/java/warning/service/DeliveryService.java) |

Why it matters: [`DeliveryService`](../src/main/java/warning/service/DeliveryService.java) only knows the interfaces. That is why the threading tests can
run with no database at all: they hand the service an in-memory DAO, and the service cannot tell
the difference.

## 2.2 Record and immutability

**In plain words.** *Immutable* means "cannot be changed after it is created". A Java `record` is a
short way to write an immutable data class.

**Picture it.** A printed train ticket versus a whiteboard. Anyone can rub out and rewrite a
whiteboard, so you must keep checking it. A printed ticket says the same thing for ever, so you can
hand copies to ten people without worry.

**Smallest example.**

```java
record Point(int x, int y) { }

Point p = new Point(2, 3);
p.x();            // 2     (reading is allowed)
// p.x = 5;       // does not compile: there is no way to change it
```

A record automatically gets a constructor, the read methods, `equals`, `hashCode` and `toString`.

**In this project.** Every request and response is a record: [`DispatchRequest`](../src/main/java/warning/dto/DispatchRequest.java), [`DispatchResult`](../src/main/java/warning/dto/DispatchResult.java),
[`ChannelSummary`](../src/main/java/warning/dto/ChannelSummary.java), [`FailurePage`](../src/main/java/warning/dto/FailurePage.java), [`FailedDelivery`](../src/main/java/warning/dto/FailedDelivery.java), and the internal [`PendingDelivery`](../src/main/java/warning/dao/PendingDelivery.java).

Why it matters here, twice:

- **Threads.** Several threads read the same [`PendingDelivery`](../src/main/java/warning/dao/PendingDelivery.java) objects. Since nobody can change
  them, no thread can see a half-changed object. Immutable objects are automatically thread-safe.
- **Tests.** Because `equals` is generated, a test can write
  [`assertEquals(DispatchResult.processed(101, 6, 2), result)`](../src/main/java/warning/dto/DispatchResult.java) and compare everything at once.

**Under the hood.** `record Point(int x, int y)` compiles to a `final` class with `private final`
fields, a constructor taking all fields (the *canonical constructor*), accessors `x()` and `y()`,
and `equals`, `hashCode` and `toString` built from every field. Two points to know:

- `final` fields have a special guarantee in the Java Memory Model: once the constructor has
  finished, any thread that gets hold of the object sees the fields fully set, with no locking.
  This is why immutable objects can be passed between threads freely.
- A record is only *shallowly* immutable. A record holding a `List` could still have that list
  changed. Here every list handed out by the DAO is wrapped with `List.copyOf(...)`, which is
  unmodifiable.

## 2.3 Enum

**In plain words.** An enum is a type with a fixed, named list of allowed values.

**Picture it.** A traffic light can be red, amber or green, and nothing else. Nobody can
accidentally set it to "purple" or "gren".

**Smallest example.**

```java
enum Light { RED, AMBER, GREEN }

Light l = Light.RED;      // fine
// Light l = "RED";       // does not compile
```

Compare with `String status = "SENTT";` which compiles happily and fails much later.

**In this project.**

| Enum | Values |
|---|---|
| [`Channel`](../src/main/java/warning/dto/Channel.java) | `EMAIL`, `SMS` |
| [`DeliveryStatus`](../src/main/java/warning/dao/DeliveryStatus.java) | `PENDING`, `SENT`, `FAILED` |
| [`DispatchOutcome`](../src/main/java/warning/dto/DispatchOutcome.java) | `PROCESSED`, `BUSY`, `NO_WORK` |
| [`DeliveryOutcome`](../src/main/java/warning/dao/DeliveryOutcome.java) | `SENT`, `REJECTED`, `IO_ERROR` |

An enum value can also carry data. [`DeliveryOutcome.REJECTED`](../src/main/java/warning/dao/DeliveryOutcome.java) knows that it is stored as status
`FAILED` with error code `"REJECTED"`. Because the status and the error code travel together inside
one value, nobody can pass a pair that makes no sense, such as "SENT with error code IO_ERROR".

## 2.4 Exceptions: checked and unchecked

**In plain words.** An exception is Java's way of saying "I could not finish; here is why". It jumps
out of the current method and up through the callers until someone catches it.

- **Checked** exceptions (for example `IOException`) must be either caught or declared with
  `throws`. The compiler forces you to think about them.
- **Unchecked** exceptions (`RuntimeException` and its children) need no declaration.

**Picture it.** A checked exception is a "wet floor" sign: an expected hazard you are told about in
advance. An unchecked exception is the ceiling falling in: nobody planned for it.

**In this project.** This distinction drives rule 4 and rule 5 from the brief:

| What happens in the gateway | Kind | Meaning | What we do |
|---|---|---|---|
| returns `false` | no exception | the gateway refused | store `FAILED / REJECTED`, carry on |
| throws `IOException` | checked, expected | network trouble | store `FAILED / IO_ERROR`, carry on |
| throws a `RuntimeException` | unchecked, unexpected | a bug | do not store anything, report to the caller |

The project's own exceptions:

- [`AlertNotFoundException`](../src/main/java/warning/service/AlertNotFoundException.java): the ID is valid but there is no such alert.
- [`DispatchFailedException`](../src/main/java/warning/service/DispatchFailedException.java): something unexpected happened during a batch. It carries the original
  cause and the counts that were saved before it.
- `IllegalArgumentException`: the input was invalid (for example alert ID 0).

## 2.5 The `finally` block

**In plain words.** Code in `finally` runs whether the `try` block finished normally or threw.

**Picture it.** "Whatever happens in the meeting, switch the lights off when you leave."

```java
lights.on();
try {
    holdMeeting();        // may throw
} finally {
    lights.off();         // always runs
}
```

**In this project.** `dispatch` marks the alert as active, and removes that mark in a `finally`.
If it did not, one exception would leave alert 101 "busy" for ever.

## 2.6 Dependency injection

**In plain words.** An object's *dependencies* are the other objects it needs. *Injection* means
they are handed to it from outside (usually through the constructor), instead of the object
creating them itself.

**Picture it.** A torch that takes batteries versus a torch with the battery glued inside. With the
first you can put in any brand, or a test battery. With the second you are stuck.

**Smallest example.**

```java
// Glued in: cannot be tested without a real database
class ReportService {
    private final Database db = new MySqlDatabase();
}

// Injected: whoever creates it decides what it gets
class ReportService {
    private final Database db;
    ReportService(Database db) { this.db = db; }
}
```

**In this project.**

```java
public DeliveryService(DeliveryDao dao, DeliveryGateway gateway, int maxConcurrentCalls, ...)
```

The service asks for "some DAO" and "some gateway". In production Spring passes the MySQL DAO and
the simulator. In tests the test passes an in-memory DAO and a gateway it controls. The service
code is identical in both cases.

**Under the hood.** There are three ways to inject: through the constructor, through a setter,
or directly into a field with `@Autowired`. This project uses only constructors, because then the
fields can be `final` (never null, never reassigned, safely visible to all threads) and the object
cannot exist in a half-wired state. `Objects.requireNonNull(dao, "dao")` in the constructor turns a
missing dependency into an immediate, named error.

### Check yourself

1. Why can the threading tests run without MySQL?
2. Why is it safe for four threads to read the same [`PendingDelivery`](../src/main/java/warning/dao/PendingDelivery.java)?
3. The gateway throws `IOException` for delivery 1007. Does the dispatch stop?

Answers: (1) The service depends on the [`DeliveryDao`](../src/main/java/warning/dao/DeliveryDao.java) interface and is handed an in-memory
implementation. (2) It is a record, so it cannot change. (3) No. It is an expected failure; 1007 is
stored as `FAILED / IO_ERROR` and the others continue.

---

# Part 3. Threads, one step at a time

This part is 35% of the marks. Keep [`service/DeliveryService.java`](../src/main/java/warning/service/DeliveryService.java) open.

## 3.1 What a thread is

**In plain words.** A thread is one line of execution: one worker following the instructions of
your program step by step. A program with one thread does one thing at a time. A program with
several threads does several things at once.

**Picture it.** One cashier serving a queue is one thread. Open four tills and you have four
threads: the queue moves four times faster, as long as customers do not need the same thing at the
same moment.

**Why this project needs threads.** A gateway call takes time (the simulator pauses 50 ms; a real
SMS provider could take a second). Eight deliveries one after another take 8 units of time. Four at
a time take about 2.

```
One thread:    [1003][1004][1005][1006][1007][1008][1009][1010]      8 units

Four threads:  [1003][1007]
               [1004][1008]
               [1005][1009]
               [1006][1010]                                          2 units
```

**Under the hood.** A Java platform thread is a thin wrapper around an operating-system thread.
Each thread has its own **stack** (its method calls and local variables). All threads share one
**heap** (the objects). So:

- Local variables are private to a thread. Nobody else can see them.
- Objects on the heap can be reached by several threads, and that is where every threading bug
  comes from.

The operating system switches between threads at moments you do not control, which is why the
order of events in two threads is unpredictable.

## 3.2 The danger: a race condition

**In plain words.** A race condition is a bug that happens only when two threads touch the same
thing at an unlucky moment. The result depends on who gets there first.

**Picture it.** Two people look at the same last seat on a booking site. Both see "1 available".
Both press Book. Without protection, both succeed, and the seat is sold twice.

**The shape of the bug** is always **check, then act**, with a gap between the two:

```
Thread A: is the seat free?   yes
Thread B: is the seat free?   yes        <-- B checked before A acted
Thread A: book it
Thread B: book it                        <-- sold twice
```

**In this project** the seat is "the pending deliveries of alert 101", and the two threads are the
two people pressing Dispatch:

```
Operator:   read pending rows of 101   -> 8 rows
Colleague:  read pending rows of 101   -> the same 8 rows
Operator:   send all 8
Colleague:  send all 8                 <-- every recipient warned twice
```

Everything in sections 3.5 and 3.6 exists to make this impossible.

**Under the hood.** There are really two separate problems:

- **Atomicity.** `count++` is three bytecode steps: read the field, add one, write it back. Another
  thread can run between any two of them.
- **Visibility.** The Java Memory Model allows a thread to keep a value in a CPU register or cache.
  Without a *happens-before* relationship, a write by one thread may never be seen by another.
  Happens-before is created by `synchronized`, `volatile`, `final` fields, the `java.util.concurrent`
  classes, and by starting a thread or getting a `Future`'s result.

Every shared field in this project is covered by one of those, as section 3.12 lists.

## 3.3 Thread pool and `ExecutorService`

**In plain words.** Creating a thread is expensive, and creating one per task could mean thousands
of threads. A *thread pool* is a fixed team of threads that is reused. You hand it tasks; it queues
them and the team works through the queue. `ExecutorService` is Java's name for such a pool.

**Picture it.** A bank with 4 counters. A hundred customers may walk in, but only 4 are served at a
time; the rest wait in line. Nobody builds a new counter for each customer.

**Smallest example.**

```java
ExecutorService pool = Executors.newFixedThreadPool(4);

pool.submit(() -> System.out.println("task 1"));
pool.submit(() -> System.out.println("task 2"));
// ... submit as many as you like; at most 4 run at once
```

**In this project.**

```java
this.workers = Executors.newFixedThreadPool(maxConcurrentCalls, new WorkerThreadFactory());
```

- `maxConcurrentCalls` is 4 by default. Each task makes exactly one gateway call. So 4 threads
  means **at most 4 gateway calls at once**. That is rule 1, and it needs no further code.
- There is **one** pool inside the **one** service object, used for every alert. That is what
  "shared across all alerts" means. If each alert had its own pool, two alerts would make 8 calls.
- When alert 101 is using all 4 workers and alert 102 is dispatched, 102's tasks wait in the queue
  and run as workers become free.
- [`WorkerThreadFactory`](../src/main/java/warning/service/DeliveryService.java) just names the threads `delivery-worker-1`, `-2` and so on, so that logs
  are readable.

```mermaid
flowchart LR
    c1["dispatch(101): 8 tasks"] --> q
    c2["dispatch(102): 6 tasks"] --> q
    q[["Work queue: LinkedBlockingQueue, FIFO, unbounded"]]
    q --> w1["delivery-worker-1"]
    q --> w2["delivery-worker-2"]
    q --> w3["delivery-worker-3"]
    q --> w4["delivery-worker-4"]
    w1 --> g["Gateway: at most 4 calls in progress"]
    w2 --> g
    w3 --> g
    w4 --> g
```

**Under the hood.** `Executors.newFixedThreadPool(4, factory)` is shorthand for:

```java
new ThreadPoolExecutor(4, 4,                          // core size = maximum size = 4
        0L, TimeUnit.MILLISECONDS,                    // idle threads are never retired
        new LinkedBlockingQueue<Runnable>(),          // unbounded FIFO queue
        factory);
```

- Threads are created lazily, one per submitted task, until there are 4. After that, new tasks go
  into the queue.
- Because the queue is unbounded, the pool never grows past 4 and never rejects a task while it is
  running. The price: a very large backlog sits in memory. That is the "everything loaded at once"
  gap in 12.2.
- The queue is first-in-first-out, so there is no fairness between alerts: a big batch queued first
  is served first.
- A task is rejected (`RejectedExecutionException`) only after `shutdown()` has been called.
- The alternative design, a `Semaphore(4)` around the gateway call with a larger pool, gives the
  same bound but adds a permit that must be released in a `finally`. The fixed pool cannot leak a
  permit.

## 3.4 `Future`: a receipt for a result that is not ready yet

**In plain words.** When you submit a task to a pool, it does not run immediately, so you cannot
get the answer immediately. Instead you get a `Future`: an object you can later ask for the answer.
Calling `get()` waits until the task has finished and then returns its result.

**Picture it.** The numbered receipt at a food counter. You order, you get a number, you wait. When
your number is called you collect the food. If the kitchen dropped your order, you find that out
when you come to collect.

**Smallest example.**

```java
Future<Integer> receipt = pool.submit(() -> 2 + 3);
int answer = receipt.get();     // waits if necessary, then gives 5
```

If the task threw an exception, `get()` throws an `ExecutionException`, with the original
exception inside it as the "cause".

**In this project** (`runBatch`): one task per delivery is submitted and the receipts are kept in a
list. Then the calling thread walks the list and calls `get()` on each. Each task returns `true`
(sent) or `false` (failed), and the caller adds them up.

```java
for (PendingDelivery delivery : pending) {
    submitted.add(workers.submit(() -> attempt(delivery)));
}
for (Future<Boolean> task : submitted) {
    if (task.get()) sent++; else failed++;      // simplified
}
```

Notice who does the counting: only the calling thread. The workers never touch `sent` or `failed`.
Data used by only one thread cannot have a race condition. This is called **thread confinement**.

**Under the hood.** `submit(Callable)` wraps the task in a `FutureTask`, which is both the thing
the worker runs and the `Future` the caller holds. It moves through states:

```
NEW -> COMPLETING -> NORMAL          (the task returned a value)
                  -> EXCEPTIONAL     (the task threw)
NEW -> CANCELLED / INTERRUPTED       (cancel() was called first)
```

- `get()` on an unfinished task parks the calling thread (it uses no CPU while waiting) and the
  worker wakes it when the task completes.
- Completing a task *happens-before* `get()` returns. So the `Boolean` the worker produced is
  safely visible to the caller without any locking.
- The lambda is submitted as a `Callable<Boolean>`, not a `Runnable`, because `attempt` returns a
  value and declares a checked exception; `Runnable.run()` can do neither.
- Why not `invokeAll(tasks)`, which submits and waits in one call? If the calling thread is
  interrupted, `invokeAll` cancels every unfinished task. That contradicts the interruption policy
  in 3.9.

## 3.5 Atomic operations

**In plain words.** *Atomic* means "happens as one indivisible step". No other thread can get in
between the check and the act, because there is no "between".

**Picture it.** A turnstile lets exactly one person through per ticket. Two people cannot squeeze
through on one ticket, however they time it.

**Smallest example.** `count++` looks like one step but is three: read, add one, write back. Two
threads can both read 5 and both write 6. `AtomicInteger.incrementAndGet()` does it as one step.

The method that matters for us is `add` on a concurrent set:

```java
Set<Long> active = ConcurrentHashMap.newKeySet();

boolean first  = active.add(101L);   // true:  101 was not there, now it is
boolean second = active.add(101L);   // false: already there
```

Even if two threads call `add(101L)` at the very same instant, **exactly one** gets `true`. The
check ("is it there?") and the act ("put it there") are a single atomic step.

**Under the hood.** Atomic classes are built on a CPU instruction called **compare-and-swap**
(CAS): "if this memory location still holds the value I expect, replace it with the new value;
tell me whether that worked". It is one hardware instruction, so nothing can interleave.

- `AtomicBoolean.compareAndSet(false, true)` is exactly that, and is how `close()` makes sure only
  the first call does the work.
- `ConcurrentHashMap.newKeySet()` returns a `Set` view backed by a `ConcurrentHashMap<Long, Boolean>`.
  `add(x)` puts the key only if it is absent and reports whether it did.
- Inside `ConcurrentHashMap`, an empty bucket is filled with a CAS; a non-empty bucket is locked
  on its first node only. So two threads adding *different* alert IDs almost never block each
  other, and two threads adding the *same* ID are serialised on that one bucket.
- The `long` alert ID is boxed to a `Long`. `Long.equals` and `hashCode` compare the number, not
  the object identity, so two different `Long` objects holding 101 are the same key.

## 3.6 The guard: how the second click is stopped

Now the race from 3.2 can be closed.

**In plain words.** Before doing anything, a dispatch tries to write the alert's ID on a shared
"currently being dispatched" list. If the ID is already there, someone else is at work, so it
answers `BUSY` and leaves.

**Picture it.** An "Occupied" sign on a meeting room door. You try to flip it. If it already says
Occupied you walk away at once; you do not stand outside waiting.

**In this project.**

```java
private final Set<Long> activeAlerts = ConcurrentHashMap.newKeySet();

if (!activeAlerts.add(alertId)) {
    return DispatchResult.busy(alertId);       // someone else has it
}
try {
    List<PendingDelivery> pending = dao.findPending(alertId);
    if (pending.isEmpty()) {
        return DispatchResult.noWork(alertId);
    }
    return runBatch(alertId, pending);
} finally {
    activeAlerts.remove(alertId);              // take the sign down, always
}
```

```mermaid
sequenceDiagram
    participant Op as Operator thread
    participant Co as Colleague thread
    participant Set as activeAlerts
    participant Dao as DeliveryDao
    Op->>Set: add(101)
    Set-->>Op: true
    Co->>Set: add(101)
    Set-->>Co: false
    Note over Co: returns BUSY at once, no query, no send
    Op->>Dao: findPending(101)
    Dao-->>Op: 8 rows
    Note over Op: sends and saves all 8, waits for every task
    Op->>Set: remove(101)
    Co->>Set: add(101) on a later click
    Set-->>Co: true
    Co->>Dao: findPending(101)
    Dao-->>Co: 0 rows
    Note over Co: returns NO_WORK
```

Three details, each of which is a likely question:

**(a) It is a try-lock, not a lock.** A normal lock (`synchronized`, or `lock()`) makes the second
thread *wait* until the first is done. Rule 2 says the second click must return `BUSY`
*immediately*. `add` never waits: it answers yes or no at once.

**(b) The rows are read *after* the sign is up.** Replay the timeline from 3.2 with the guard:

```
Operator:   add(101)  -> true
Colleague:  add(101)  -> false  -> returns BUSY, reads nothing, sends nothing
Operator:   read pending rows -> 8 rows, send them, save results
Operator:   remove(101)
Colleague (pressing again later):  add(101) -> true, read pending -> 0 rows -> NO_WORK
```

If the rows were read *before* taking the guard, both could have read the same 8 rows.

**(c) The sign comes down only when everything is finished.** `runBatch` does not return until
every task has completed and saved its result. Only then does `finally` remove the ID. If it were
removed earlier, a new dispatch could read rows whose messages are still in flight.

**Under the hood.** Alternatives that were considered, and why the set won:

| Option | Problem |
|---|---|
| `synchronized` method or block | blocks the second caller; also would serialise *all* alerts, not just the same one |
| One `ReentrantLock` per alert, with `tryLock()` | correct, but needs a map of locks and a way to clean up locks for finished alerts |
| A `Semaphore(1)` per alert | same bookkeeping as the lock |
| `ConcurrentHashMap.newKeySet()` | one line; an entry exists only while the alert is active, so it cleans itself up |

The guard is also why the existence check comes *before* it. Two simultaneous calls for an unknown
ID should both get "not found". If the guard came first, one of them would get `BUSY`.

## 3.7 One worker's job: `attempt`

Each task does this for one delivery:

```java
DeliveryOutcome outcome;
try {
    boolean accepted = gateway.send(id, channel, destination, message);   // 1. send
    outcome = accepted ? DeliveryOutcome.SENT : DeliveryOutcome.REJECTED;
} catch (InterruptedIOException e) {
    throw e;                                   // cancelled; see 3.9
} catch (IOException e) {
    outcome = DeliveryOutcome.IO_ERROR;
}
dao.recordOutcome(id, outcome);                                           // 2. save
return outcome.isSent();                                                  // 3. report
```

The order matters. **Send first, then save.** While the gateway call is in progress the worker
holds no database connection (rule 3). Only when it has an answer does it borrow a connection,
write one row, and give the connection back.

```mermaid
sequenceDiagram
    participant W as Worker thread
    participant G as DeliveryGateway
    participant D as JdbcDeliveryDao
    participant P as HikariCP pool
    participant M as MySQL
    W->>G: send(id, channel, destination, message)
    Note over W,G: no connection is held during this call
    G-->>W: true, false or IOException
    W->>D: recordOutcome(id, outcome)
    D->>P: borrow a connection
    D->>M: BEGIN
    D->>M: UPDATE deliveries ... WHERE id = ? AND status = 'PENDING'
    M-->>D: 1 row changed
    D->>M: COMMIT
    D->>P: return the connection
    D-->>W: done
```

**Under the hood.** The order "send, then save" decides which failure you get if the program dies
in between:

| Order | If it dies between the two steps | Delivery guarantee |
|---|---|---|
| send, then save (this project) | the message went out but the row is still `PENDING`; the next dispatch sends it again | **at least once** (a duplicate is possible) |
| save "SENT", then send | the row says `SENT` but nothing went out | **at most once** (a loss is possible) |

Exactly-once is impossible with two separate systems unless the gateway accepts an idempotency key
(10.3). For a public warning, a rare duplicate is the safer failure than a silent loss.

## 3.8 When something goes wrong in a worker

| What happened | Is it expected? | The row ends as | Does the batch continue? |
|---|---|---|---|
| Gateway returned `false` | yes | `FAILED / REJECTED` | yes |
| Gateway threw `IOException` | yes | `FAILED / IO_ERROR` | yes |
| Gateway threw some other exception | no | stays `PENDING` | yes, but the caller is told at the end |
| Saving the result failed (database error) | no | stays `PENDING` | yes, but the caller is told at the end |

For the unexpected cases, the task's `Future.get()` throws. The calling thread does **not** stop
there. It notes the problem, keeps collecting the other receipts, and only when all are in does it
throw [`DispatchFailedException`](../src/main/java/warning/service/DispatchFailedException.java), which carries the cause and the counts that were saved.

**Picture it.** A teacher collecting 8 exam papers. One student's paper is torn. The teacher still
collects the other 7 before going to the office to report the torn one. She does not run out of the
room with half the papers uncollected.

Why wait: rule 5, and the guard. If the caller left early, the alert's "Occupied" sign would come
down while other workers were still sending.

**Under the hood.** How the exception travels from a worker to the caller:

1. The task throws inside the worker thread. `FutureTask` catches it and stores it; the worker
   thread itself survives and takes the next task.
2. The caller's `get()` throws `ExecutionException`. The original exception is its `getCause()`.
3. `runBatch` keeps the first cause. Later ones are attached with `addSuppressed`, so none is lost
   and all appear in the stack trace.
4. A task cancelled before it started makes `get()` throw `CancellationException` (see 3.10).
5. At the end, one [`DispatchFailedException(alertId, sent, failed, cause)`](../src/main/java/warning/service/DispatchFailedException.java) is thrown.

Completed saves are not undone, because each was its own committed transaction (4.6).

## 3.9 Interruption

**In plain words.** You cannot force a Java thread to stop. You can only *ask* it, by calling
`interrupt()`. That sets a flag on the thread. If the thread is waiting (sleeping, or blocked in
`get()`), the wait ends with an `InterruptedException`. What happens next is the thread's choice.

**Picture it.** A tap on the shoulder. It does not drag you out of the room; it tells you someone
wants you to stop. You may finish what you must finish first.

**The decision in this project** (the brief asks you to "explain your interruption policy"):

> If the thread that called `dispatch` is interrupted, the batch is **not** cancelled. The caller
> keeps waiting until every delivery is finished and saved, and then puts the interrupt flag back.

```java
} catch (InterruptedException e) {
    interrupted = true;                       // remember the tap, keep waiting
}
...
if (interrupted) {
    Thread.currentThread().interrupt();       // put the flag back before returning
}
```

Why not just stop? The workers are already sending. If the caller walked away and the guard came
down, a new dispatch could resend messages that are in flight but not yet saved. That is the
duplicate again.

Why put the flag back? Catching `InterruptedException` clears the flag. Whoever called us may also
want to know about the interrupt. Swallowing it silently is a well-known mistake.

One more case: a *worker* can be interrupted too (only at forced shutdown, next section). Then the
gateway call ends with `InterruptedIOException`. That is a kind of `IOException`, but it does not
mean "delivery failed"; it means "we do not know". So it is caught first and rethrown, and the row
stays `PENDING` rather than being wrongly marked `FAILED`.

**Under the hood.**

- `thread.interrupt()` sets a boolean flag on the thread. Blocking JDK methods (`Thread.sleep`,
  `Object.wait`, `Future.get`, `BlockingQueue.take`, `CountDownLatch.await`) check it, throw
  `InterruptedException`, and **clear the flag** as they do so. That clearing is why the code must
  set it again with `Thread.currentThread().interrupt()`.
- Code that is busy computing, or blocked in a classic socket read, does **not** notice an
  interrupt. The simulator notices because it uses `Thread.sleep`. A real gateway client would
  need connect and read timeouts to be stoppable.
- `InterruptedIOException extends IOException`. Java picks the first matching `catch`, so the
  `catch (InterruptedIOException e)` must be written above `catch (IOException e)`.

## 3.10 Shutting down cleanly

**In plain words.** The pool's threads keep the program alive. When the service is closed, they
must be stopped, without losing work that is in progress.

**Picture it.** Closing a shop. First lock the front door so no new customers come in. Let the
people already inside finish. If someone is still browsing after closing time, ask them firmly to
leave.

**In this project** (`close()`):

| Step | Code | Meaning |
|---|---|---|
| 1 | `closed.compareAndSet(false, true)` | only the first call to `close()` does anything |
| 2 | `workers.shutdown()` | lock the door: no new tasks; running and queued ones continue |
| 3 | `workers.awaitTermination(30 s)` | let customers finish |
| 4 | `workers.shutdownNow()` | closing time passed: interrupt the workers |
| 5 | cancel the tasks that never started | so that a caller waiting on their receipts is released, not left waiting for ever |

After closing, any operation throws [`ServiceClosedException`](../src/main/java/warning/service/ServiceClosedException.java), a kind of `IllegalStateException`.

```mermaid
flowchart TD
    a["close()"] --> b{"closed.compareAndSet(false, true)"}
    b -- "false: already closed" --> z["return"]
    b -- "true" --> c["workers.shutdown(): accept no new tasks"]
    c --> d{"All tasks finished within 30 s?"}
    d -- "yes" --> z
    d -- "no" --> e["workers.shutdownNow(): interrupt running workers"]
    e --> f["cancel the tasks that never started"]
    f --> z
```

**Under the hood.**

| | `shutdown()` | `shutdownNow()` |
|---|---|---|
| New tasks | rejected | rejected |
| Queued tasks | still run | removed from the queue and returned as a `List<Runnable>` |
| Running tasks | finish normally | their threads are interrupted |

- The returned runnables are the `FutureTask`s from `submit`. Calling `cancel(false)` on each makes
  a caller blocked in `get()` wake up with `CancellationException`. Without that step, a dispatch
  waiting on a never-started task would wait for ever.
- The worker threads are non-daemon, so the JVM cannot exit while a save is in progress. That is
  also why `close()` must be called: otherwise the program would never end.
- A dispatch that passes `ensureOpen()` just before `close()` runs gets `RejectedExecutionException`
  from `submit`. `runBatch` catches it, still waits for the tasks that were accepted, then throws.

## 3.11 The whole dispatch, start to finish

You now know every piece. Here is [`dispatch(new DispatchRequest(101))`](../src/main/java/warning/dto/DispatchRequest.java) in order:

| Step | What happens | Concept |
|---|---|---|
| 0 | [`new DispatchRequest(101)`](../src/main/java/warning/dto/DispatchRequest.java) checks the ID is positive | validation (Part 6) |
| 1 | The security proxy checks the caller is an operator | Part 9 |
| 2 | `ensureOpen()`: has the service been closed? | 3.10 |
| 3 | `requireExistingAlert(101)`: does alert 101 exist? | cache (Part 7), DAO (Part 4) |
| 4 | `activeAlerts.add(101)`: take the guard, or return `BUSY` | 3.5, 3.6 |
| 5 | `dao.findPending(101)`: load 8 rows, or return `NO_WORK` | Part 4 |
| 6 | Submit 8 tasks to the pool; keep 8 futures | 3.3, 3.4 |
| 7 | 4 workers at a time: send, then save | 3.7 |
| 8 | The caller waits for all 8 and counts | 3.4, 3.8 |
| 9 | `finally`: release the guard | 2.5, 3.6 |
| 10 | Return `PROCESSED 8 / 6 / 2`, or throw [`DispatchFailedException`](../src/main/java/warning/service/DispatchFailedException.java) | 3.8 |

```mermaid
flowchart TD
    a["dispatch(request)"] --> b{"Service open?"}
    b -- "no" --> b1["ServiceClosedException"]
    b -- "yes" --> c{"Alert exists?"}
    c -- "no" --> c1["AlertNotFoundException"]
    c -- "yes" --> d{"activeAlerts.add succeeded?"}
    d -- "no" --> d1["return BUSY"]
    d -- "yes" --> e["findPending"]
    e --> f{"Any pending rows?"}
    f -- "no" --> f1["return NO_WORK"]
    f -- "yes" --> g["submit one task per row, wait for all of them"]
    g --> h{"Any unexpected failure?"}
    h -- "no" --> h1["return PROCESSED"]
    h -- "yes" --> h2["throw DispatchFailedException"]
    f1 --> r["finally: activeAlerts.remove"]
    h1 --> r
    h2 --> r
```

## 3.12 Why there is no `synchronized` anywhere

`synchronized` is the keyword most people learn first for thread safety. This code has none, and
does not need it, because each piece of shared data is protected in a simpler way:

| Data | How it is kept safe |
|---|---|
| `activeAlerts` | a concurrent set with an atomic `add` |
| `closed` | an `AtomicBoolean` |
| the thread pool | built to be shared |
| `dao`, `gateway` | `final` fields; never reassigned |
| `sent`, `failed` counts | local variables of one thread (thread confinement) |
| requests, results, pending rows | immutable records |

The three tools, in order of preference: **do not share it** (confinement), **do not change it**
(immutability), **use a ready-made concurrent type**. Explicit locks are the last resort.

### Check yourself

1. Why does a pool of 4 threads guarantee at most 4 gateway calls?
2. What would go wrong if `findPending` were called before `activeAlerts.add`?
3. Why is `activeAlerts.remove` inside `finally`?
4. A worker's save fails with a database error. Does the caller find out immediately?
5. Why is `InterruptedIOException` not stored as `IO_ERROR`?

Answers: (1) Each task makes one call and at most 4 tasks run at a time. (2) Two dispatches could
both read the same pending rows before either took the guard, and both would send them. (3) So the
alert is released even when an exception is thrown; otherwise it would stay busy for ever. (4) No.
The caller first waits for all the other tasks, then throws [`DispatchFailedException`](../src/main/java/warning/service/DispatchFailedException.java). (5) It means
the call was cancelled and the result is unknown, so the row must stay `PENDING`.

---

# Part 4. The database

## 4.1 Connection and connection pool

**In plain words.** To talk to MySQL a program needs a *connection*: an open line to the database
server. Opening one is slow, so programs keep a few open and reuse them. That set is a *connection
pool*. This project uses HikariCP, with 10 connections.

**Picture it.** A company with 10 phone lines. An employee picks up a free line, makes a call, and
hangs up so the next person can use it. If someone keeps a line while they go for lunch, others
have to wait.

**In this project.** That is rule 3: a worker must not keep a connection while it waits for the
gateway. It borrows one only for the few milliseconds it takes to save the result.

**Under the hood.** Opening a MySQL connection means a TCP handshake, a login exchange and
session setup: several network round trips. HikariCP keeps connections open and hands them out.

- `spring.datasource.hikari.maximum-pool-size=10`. With 4 workers plus report readers, a worker
  never waits for a connection.
- If all 10 were in use, `getConnection()` would block, by default for up to 30 seconds, and then
  throw. That is how a held connection turns into an outage.
- If the worker limit were raised above the pool size, workers would queue for connections after
  their gateway calls. Keep the pool at least as large as the number of workers.

## 4.2 DAO

**In plain words.** DAO means *data access object*: the one class that contains all the SQL. The
rest of the program calls ordinary Java methods and never sees SQL, connections or result sets.

**Picture it.** The storekeeper from Part 1. Ask for "the pending deliveries of alert 101" and you
get a list. How it is fetched is the storekeeper's business.

**In this project.** The interface [`DeliveryDao`](../src/main/java/warning/dao/DeliveryDao.java) has five methods:

| Method | In plain words |
|---|---|
| `alertExists(alertId)` | is there such an alert? |
| `findPending(alertId)` | give me the work to do |
| `recordOutcome(deliveryId, outcome)` | save one result |
| `summariseByChannel(alertId)` | counts per channel |
| `findFailures(alertId, limit, offset)` | one page of failures |

[`JdbcDeliveryDao`](../src/main/java/warning/dao/JdbcDeliveryDao.java) implements them. All SQL is at the top of that class as constants, and the same
statements are repeated in [`db/queries.sql`](../db/queries.sql) for reading.

```mermaid
classDiagram
    class DeliveryDao {
        <<interface>>
        alertExists(alertId)
        findPending(alertId)
        recordOutcome(deliveryId, outcome)
        summariseByChannel(alertId)
        findFailures(alertId, limit, offset)
    }
    DeliveryDao <|.. JdbcDeliveryDao : MySQL
    DeliveryDao <|.. CachingDeliveryDao : adds a cache
    DeliveryDao <|.. InMemoryDeliveryDao : tests
    CachingDeliveryDao o-- DeliveryDao : wraps
    DeliveryService --> DeliveryDao : uses
```

## 4.3 Parameterised SQL

**In plain words.** Never build SQL by gluing text and user input together. Write the statement
with `?` placeholders and pass the values separately.

**Smallest example.**

```java
// Dangerous
String sql = "SELECT * FROM alerts WHERE id = " + userInput;
// If userInput is  "1 OR 1=1"  every row comes back. This is SQL injection.

// Safe
String sql = "SELECT * FROM alerts WHERE id = ?";
jdbc.query(sql, mapper, userInput);      // the value can never become SQL
```

**In this project.** Every statement uses `?`. Nothing is concatenated.

## 4.4 `JdbcTemplate` and `RowMapper`

**In plain words.** Plain JDBC needs a lot of repeated code: get a connection, prepare the
statement, set the parameters, run it, loop over the rows, close everything, handle errors.
`JdbcTemplate` (from Spring) does all of that. You supply only two things: the SQL, and a
`RowMapper` that says how to turn one row into one object.

**Smallest example.**

```java
List<FailedDelivery> list = jdbc.query(
        "SELECT d.id, r.display_name, d.channel, d.error_code FROM ...",
        (row, index) -> new FailedDelivery(
                row.getLong("id"),
                row.getString("display_name"),
                Channel.valueOf(row.getString("channel")),
                row.getString("error_code")),
        alertId);
```

**In this project.** There are three mappers: `mapPending`, `mapSummary`, `mapFailure`. Each reads
named columns and calls a constructor. This is what the brief means by "map explicitly": nothing is
copied automatically, so nothing unintended can slip into a response.

`JdbcTemplate` also borrows the connection and **always returns it**, even when an error occurs,
and it turns JDBC's checked `SQLException` into Spring's unchecked `DataAccessException`.

**Under the hood.** For each call `JdbcTemplate`:

1. gets a connection (the one bound to the current transaction if there is one, otherwise a fresh
   one from the pool);
2. creates a `PreparedStatement` and binds each `?` by position. The value is sent separately from
   the SQL text, which is what makes injection impossible;
3. executes, and for a query calls your `RowMapper` once per row;
4. closes the statement and releases the connection in a `finally`;
5. translates any `SQLException` into a subclass of `DataAccessException` (for example
   `DuplicateKeyException`, `CannotGetJdbcConnectionException`), which is unchecked and does not
   depend on the database vendor.

The mappers add two checks of their own: an unknown channel, or a pending row with no destination,
throws `DataRetrievalFailureException` rather than passing bad data on.

## 4.5 The four queries, one at a time

### Query 1: load pending work

```sql
SELECT d.id, d.channel,
       CASE d.channel WHEN 'SMS' THEN r.phone WHEN 'EMAIL' THEN r.email END AS destination,
       a.message
  FROM deliveries d
  JOIN alerts a     ON a.id = d.alert_id
  JOIN recipients r ON r.id = d.recipient_id
 WHERE d.alert_id = ? AND d.status = 'PENDING'
 ORDER BY d.id
```

Read it as: "for every pending delivery of this alert, bring the alert's message and the
recipient's contact, in one go".

- **`JOIN`** stitches the three tables together, so one query is enough. The alternative, one query
  for the deliveries and then one more query per delivery for its recipient, is the **N+1 problem**:
  1,000 deliveries would mean 1,001 queries.
- **`CASE`** chooses the phone for an SMS delivery and the email for an email delivery. An SMS can
  never be sent to an email address.

### Query 2: record an outcome

```sql
UPDATE deliveries
   SET status = ?, error_code = ?, attempt_count = attempt_count + 1
 WHERE id = ? AND status = 'PENDING'
```

- One statement changes all three columns together.
- `attempt_count = attempt_count + 1` is calculated by MySQL itself. Reading the number in Java,
  adding one and writing it back would be a check-then-act race (3.2).
- `AND status = 'PENDING'` means: only if nobody has decided this row already. A row that is `SENT`
  cannot be turned into `FAILED` by mistake.
- An `UPDATE` reports how many rows it changed. The code checks that the number is exactly 1. If it
  is 0, the row was not pending (or does not exist), and an exception is thrown.

### Query 3: summarise by channel

```sql
SELECT channel, COUNT(*) AS total,
       SUM(status = 'PENDING') AS pending,
       SUM(status = 'SENT')    AS sent,
       SUM(status = 'FAILED')  AS failed
  FROM deliveries WHERE alert_id = ?
 GROUP BY channel ORDER BY channel
```

- `GROUP BY channel` makes one output row per channel.
- The trick: in MySQL `status = 'SENT'` is `1` when true and `0` when false. Adding up those ones
  with `SUM` counts the sent rows. This is called **conditional aggregation**.
- Why not `GROUP BY channel, status`? That would give a row only for combinations that exist. A
  channel with no failures would simply have no "failed" row, and the brief asks for a zero.

Example result for alert 101 after dispatch:

| channel | total | pending | sent | failed |
|---|---|---|---|---|
| EMAIL | 5 | 0 | 4 | 1 |
| SMS | 5 | 0 | 3 | 2 |

### Query 4: page through failures

```sql
SELECT d.id, r.display_name, d.channel, d.error_code
  FROM deliveries d JOIN recipients r ON r.id = d.recipient_id
 WHERE d.alert_id = ? AND d.status = 'FAILED'
 ORDER BY d.id LIMIT ? OFFSET ?
```

- **Paging** means showing results a screenful at a time. `LIMIT 2 OFFSET 0` is the first two rows;
  `LIMIT 2 OFFSET 2` is the next two.
- `ORDER BY d.id` is essential. Without a fixed order the database may return rows in any order,
  and page 2 could repeat something from page 1.
- The limit and offset are applied **in SQL**. Loading every failure into Java and cutting the list
  there would waste memory and time.
- Only four columns are selected. Phone, email and message are never even read, so they cannot
  leak into the response.

## 4.6 Transactions

**In plain words.** A transaction is a group of database changes that must all happen or none
happen. You either `COMMIT` (make them permanent) or `ROLLBACK` (undo them).

**Picture it.** A bank transfer: take 100 from Asha, give 100 to Bilal. If the power fails after
the first half, the money must not vanish. Both steps, or neither.

**Smallest example.**

```sql
START TRANSACTION;
UPDATE accounts SET balance = balance - 100 WHERE id = 1;
UPDATE accounts SET balance = balance + 100 WHERE id = 2;
COMMIT;        -- or ROLLBACK if anything went wrong
```

**In this project.** Only `recordOutcome` uses an explicit transaction, through Spring's
`TransactionTemplate`:

```java
transactions.executeWithoutResult(transaction -> {
    int changed = jdbc.update(RECORD_OUTCOME_SQL, ...);
    if (changed != 1) {
        throw new JdbcUpdateAffectedIncorrectNumberOfRowsException(...);   // causes a rollback
    }
});
```

If the body finishes normally, the template commits. If the body throws, it rolls back.

Things to know:

- **Keep transactions short.** A transaction keeps a connection and holds locks on the rows it
  touched. Here it lasts for one `UPDATE`, a fraction of a millisecond.
- **Never across a gateway call.** This is why the worker sends first and opens the transaction
  only afterwards.
- **The reads have no explicit transaction.** A single `SELECT` is complete in itself.
- **`TransactionTemplate` versus `@Transactional`.** Spring also offers an annotation,
  `@Transactional`, that starts a transaction around a whole method. The template was chosen
  because the start and end are visible in the code and it works even when the class is created
  with plain `new` in a test.
- An honest remark: with only one `UPDATE`, there is little to roll back. The transaction is there
  because the brief asks for one and because it keeps the method correct if a second statement is
  added later.

**Under the hood.**

**ACID** is the name for the four promises a transaction makes:

| Letter | Promise | Here |
|---|---|---|
| **A**tomicity | all or nothing | the `UPDATE` and its row-count check commit or roll back together |
| **C**onsistency | constraints always hold | the `CHECK`, `FOREIGN KEY` and `UNIQUE` rules in 1.6 |
| **I**solation | concurrent transactions do not see each other's half-done work | InnoDB's default level is `REPEATABLE READ` |
| **D**urability | once committed, it survives a crash | InnoDB writes a redo log before confirming the commit |

How `TransactionTemplate` works:

1. It asks the transaction manager for a connection and switches off autocommit.
2. It binds that connection to the **current thread** (a `ThreadLocal`).
3. `JdbcTemplate` calls made inside the callback find the bound connection and use it, so they are
   all in the same transaction.
4. If the callback returns normally it commits; if the callback throws a `RuntimeException` or
   `Error` it rolls back and rethrows. Then it restores autocommit and returns the connection.

Because the transaction is bound to a thread, each worker has its own. One worker's rollback cannot
affect another worker's save.

Reads here need no transaction because of **MVCC** (multi-version concurrency control): InnoDB
keeps old versions of rows, so a `SELECT` reads a consistent snapshot and neither blocks writers
nor is blocked by them. A summary requested during a dispatch simply sees the rows committed so far.

## 4.7 Locking: three layers of protection

**In plain words.** A lock stops two parties from changing the same thing at the same time.

There are two styles:

- **Pessimistic**: "I expect a clash, so I lock first, then work." Like taking the only key to a
  room before you start.
- **Optimistic**: "A clash is unlikely, so I work first, and check at the end that nothing changed
  under me." Like editing a shared document and being warned on save if someone else edited it.

This project has three layers:

| Layer | Where | Style | Stops |
|---|---|---|---|
| 1 | `activeAlerts` in the service | try-lock in memory | two dispatches of the same alert |
| 2 | `WHERE status = 'PENDING'` plus the "exactly 1 row" check | optimistic | overwriting a row that is already decided |
| 3 | the row lock MySQL takes during the `UPDATE` | pessimistic, held only until commit | two writers changing one row at the same instant |

Why not lock each row with `SELECT ... FOR UPDATE` before sending (the pessimistic way)? The lock
and its connection would have to be held for the whole gateway call. That breaks rule 3.

Why have layer 2 when layer 1 already prevents overlap? Belt and braces. If the guard were ever
bypassed, layer 2 turns a silent double-write into a loud error.

```mermaid
sequenceDiagram
    participant A as Writer A
    participant R as MySQL row 1003
    participant B as Writer B
    A->>R: UPDATE ... WHERE id = 1003 AND status = 'PENDING'
    R-->>A: 1 row changed, A holds the row lock
    B->>R: UPDATE ... WHERE id = 1003 AND status = 'PENDING'
    Note over B: waits for the row lock
    A->>R: COMMIT, status is now SENT
    R-->>B: 0 rows changed
    Note over B: the count is not 1, so B throws and rolls back
```

**Under the hood.** An `UPDATE` that finds its row by primary key takes an **exclusive record
lock** on that one row of the clustered index and holds it until commit or rollback. A second
writer of the same row waits (up to `innodb_lock_wait_timeout`, 50 seconds by default). When the
first commits, the second re-reads the *latest* committed row, sees that `status` is no longer
`PENDING`, and matches nothing. Layer 3 makes the two writers take turns; layer 2 makes the loser
notice. In normal running the diagram above never happens, because layer 1 keeps two dispatches of
one alert apart.

### Check yourself

1. Why must a worker not hold a connection during the gateway call?
2. What does `attempt_count = attempt_count + 1` avoid?
3. `recordOutcome` updates 0 rows. What happens?
4. Why does the summary use `SUM(status = 'SENT')` and not `GROUP BY channel, status`?

Answers: (1) Connections are few; a slow gateway would use them all up and block everyone else.
(2) A read-then-write race in Java. (3) An exception is thrown, the transaction rolls back, and the
task fails, which reaches the caller as [`DispatchFailedException`](../src/main/java/warning/service/DispatchFailedException.java). (4) To get a zero for a status
that has no rows.

---

# Part 5. Indexes

This is most of the "MySQL queries and indexing" 25%.

## 5.1 What an index is

**In plain words.** An index is an extra, sorted structure that lets the database jump straight to
the rows it wants, instead of reading the whole table.

**Picture it.** The index at the back of a textbook. To find "transaction" you do not read all 600
pages. You look in the alphabetical index, find "transaction: 214", and open page 214.

Without an index the database does a **full table scan**: it reads every row and checks each one.
With 200,000 deliveries, that is 200,000 rows read to find 20.

Two facts about MySQL's InnoDB engine:

- The table itself is stored sorted by its primary key. That is the **clustered index**.
- Any other index (a **secondary index**) stores the indexed columns plus the primary key, so that
  MySQL can go from the index entry to the full row.

```mermaid
flowchart TD
    root["Root page"]
    root --> b1["Branch page: alert_id 1 to 50"]
    root --> b2["Branch page: alert_id 51 to 100"]
    b1 --> l1["Leaf page: (50, FAILED, 98006) (50, FAILED, 98016) ..."]
    b1 --> l2["Leaf page: (50, PENDING, 98007) (50, PENDING, 98008) ..."]
    l1 -.->|"next leaf"| l2
    l1 ==>|"look up primary key 98006"| row["Clustered index: the full row 98006"]
```

**Under the hood.** An InnoDB index is a **B+tree**:

- It is a tree of 16 KB pages. Branch pages hold keys and pointers to child pages; only **leaf**
  pages hold the entries.
- It stays balanced, so every lookup walks the same small number of levels: typically 3 or 4 even
  for many millions of rows. That is the "log n" cost of an index lookup.
- Leaf pages are linked to each other in key order. A range read finds the first entry and then
  simply follows the leaves, which is why "read the next 60 in order" is cheap.
- A leaf entry of a **secondary** index holds the indexed columns plus the primary key. To get any
  other column, MySQL takes that primary key and does a second lookup in the clustered index. That
  second step is the cost a covering index (5.5) removes.

## 5.2 An index on several columns

**In plain words.** An index can cover more than one column. The entries are sorted by the first
column, then within that by the second, then by the third.

**Picture it.** A phone book is sorted by surname, then by first name. Finding "Khan, Bilal" is
quick. Finding everyone called "Bilal" regardless of surname is not: the book's order does not help
you, and you must read every page.

That is the key rule: **a multi-column index helps only if you use its columns from the left.**

## 5.3 The pagination index and why the columns are in that order

The query (failures of one alert, a page at a time):

```sql
WHERE d.alert_id = ? AND d.status = 'FAILED'  ORDER BY d.id  LIMIT ? OFFSET ?
```

The index ([`db/reporting-index.sql`](../db/reporting-index.sql)):

```sql
CREATE INDEX idx_deliveries_alert_status_id ON deliveries (alert_id, status, id);
```

The rule for ordering columns: **first the columns tested with `=`, then the column you sort by.**

Imagine the index as a sorted list:

```
alert_id | status  | id
---------+---------+------
   50    | FAILED  | 98006
   50    | FAILED  | 98016      <-- all the failures of alert 50 sit together,
   50    | FAILED  | 98026          already in id order
   50    | PENDING | 98007
   50    | SENT    | 98001
   51    | FAILED  | ...
```

1. `alert_id = 50` and `status = 'FAILED'`: MySQL jumps straight to the start of that block.
2. Inside the block the entries are already sorted by `id`, so `ORDER BY d.id` costs nothing.
3. It reads `LIMIT + OFFSET` entries and stops.

Measured on 200,000 rows, for `LIMIT 20 OFFSET 40`:

| | Without the index | With the index |
|---|---|---|
| Rows read from `deliveries` | 2,000 | 60 |
| Sorting | yes (a "filesort") | none |
| Time | about 0.94 ms | about 0.07 ms |

The same index also serves "load pending work", which filters on `alert_id` and
`status = 'PENDING'` and sorts by `id`.

## 5.4 `EXPLAIN`: asking the database how it will run a query

**In plain words.** Put `EXPLAIN` in front of a `SELECT` and MySQL tells you its plan instead of
running the query. `EXPLAIN ANALYZE` runs it and reports what actually happened.

How to read the columns:

| Column | Question it answers | What you want to see |
|---|---|---|
| `type` | how are rows found? | `const` / `eq_ref` (one row by key) or `ref` (index lookup). `ALL` means a full scan |
| `key` | which index was used? | the one you created |
| `key_len` | how much of the index was used for the lookup? | long enough to include all your `=` columns |
| `rows` | how many rows does it expect to look at? | a small number |
| `filtered` | what percentage of those rows will be kept? | 100: nothing read and thrown away |
| `Extra` | notes | `Using index` is good. `Using filesort` and `Using temporary` are extra work |

A worked reading, for the failures query with the index:

```
table d | type ref | key idx_deliveries_alert_status_id | key_len 74 | ref const,const | filtered 100 | Extra (none)
```

- `type ref`, `ref const,const`: an index lookup using two fixed values (the alert ID and
  `'FAILED'`).
- `key_len 74`: 8 bytes for the `BIGINT` alert ID plus 66 for the `VARCHAR(16)` status. So both
  columns were used to find the starting point.
- `filtered 100` and no `Using where`: every entry read is a match.
- No `Using filesort`: no sorting was needed.

[`db/EXPLAIN.md`](../db/EXPLAIN.md) has the complete output, and [`db/explain-at-scale.sql`](../db/explain-at-scale.sql) reproduces it.

## 5.5 Covering index (the second index)

**In plain words.** Normally an index only tells MySQL *where* the row is; MySQL then goes to the
row to fetch the other columns. If the index already contains **every** column the query needs,
MySQL never visits the row. Such an index is called *covering*.

**Picture it.** You want every chapter's title and page number. The table of contents already has
both. You never open the chapters.

The summary query needs only three columns: `alert_id`, `channel`, `status`.

```sql
CREATE INDEX idx_deliveries_alert_channel_status ON deliveries (alert_id, channel, status);
```

| | Without | With |
|---|---|---|
| Visits to the table rows | 2,000 | 0 (`Extra: Using index`) |
| Temporary table and sort | yes | no |
| Time | about 1.85 ms | about 0.40 ms |

There is a second benefit: inside one alert the entries are ordered by channel, so the groups
arrive already grouped and already sorted.

## 5.6 Indexes are not free

Every index must be kept up to date. When a delivery's status changes, MySQL must also move its
entry in **every** index that contains `status`. Here that is both secondary indexes.

**The rule to remember: indexes make reads faster and writes slower.** Add one when a query needs
it and you can show the benefit with `EXPLAIN`, not "just in case".

The summary index was not asked for by the brief. It is in the same file and can be dropped on its
own.

**Under the hood.** When `recordOutcome` changes `status` from `PENDING` to `SENT`:

- the row in the clustered index is updated in place;
- in `idx_deliveries_alert_status_id` the entry `(101, PENDING, 1003)` is marked deleted and a new
  entry `(101, SENT, 1003)` is inserted elsewhere in the tree, because the entry's position depends
  on `status`;
- the same happens in `idx_deliveries_alert_channel_status`.

So one logical write becomes three physical ones. An index on a column that is updated often costs
more than an index on a column that never changes.

Other things that decide whether an index is worth it: **selectivity** (an index on a column with
only three distinct values, such as `status` alone, narrows very little; here it is useful only
because `alert_id` comes first), and whether the optimizer's statistics are fresh (`ANALYZE TABLE`).

## 5.7 A limit worth knowing: deep pages

`OFFSET 100000` does not jump to row 100,000. MySQL still walks past the first 100,000 entries. Page
1 is fast; page 5,000 is slow.

The fix is **keyset pagination**: remember the last ID you showed and ask for "the next 20 after
it": `AND d.id > ? ORDER BY d.id LIMIT 20`. The same index serves it. The brief asks for limit and
offset, so that is what is implemented.

### Check yourself

1. An index on `(alert_id, status, id)`. Does it help `WHERE status = 'FAILED'` alone?
2. Why is `id` the last column of the pagination index?
3. What does `Using index` in the `Extra` column mean?
4. Why not add an index on every column?

Answers: (1) No. The first column, `alert_id`, is not used, so the order does not help (the phone
book and "everyone called Bilal"). (2) Because the query sorts by `id`; with the two `=` columns
first, the matching entries are already in `id` order. (3) The index is covering; the table rows
are not read. (4) Each index slows down every write that touches its columns and takes space.

---

# Part 6. DTOs and validation

## 6.1 What a DTO is

**In plain words.** DTO means *data transfer object*: a simple object whose only job is to carry
data across a boundary, here between the caller and the service.

**Picture it.** A form. A request DTO is the form you hand in; a response DTO is the slip you get
back. The form has exactly the boxes that are needed and no others.

**In this project.**

| DTO | Direction | Fields |
|---|---|---|
| [`DispatchRequest`](../src/main/java/warning/dto/DispatchRequest.java) | in | `alertId` |
| [`FailurePage`](../src/main/java/warning/dto/FailurePage.java) | in | `alertId, limit, offset` |
| [`DispatchResult`](../src/main/java/warning/dto/DispatchResult.java) | out | `alertId, outcome, attempted, sent, failed` |
| [`ChannelSummary`](../src/main/java/warning/dto/ChannelSummary.java) | out | `channel, total, pending, sent, failed` |
| [`FailedDelivery`](../src/main/java/warning/dto/FailedDelivery.java) | out | `deliveryId, displayName, channel, errorCode` |

## 6.2 Validation at the door (fail fast)

**In plain words.** Check input at the earliest possible moment and refuse it there. Do not let bad
data travel into the program and cause a confusing error later.

**Picture it.** A security guard at the entrance, rather than discovering the problem in the
boardroom.

**Smallest example.** Java has a standard way to state such rules: **Bean Validation**. Each rule is
an annotation, called a *constraint*, written next to the field it applies to:

```java
public record FailurePage(
        @Positive(message = Constraints.POSITIVE) long alertId,
        @Range(min = 1, max = 50, message = "must be between {min} and {max}") int limit,
        @PositiveOrZero(message = Constraints.NOT_NEGATIVE) int offset) {

    public FailurePage(long alertId, int limit, int offset) {
        this.alertId = alertId;
        this.limit = limit;
        this.offset = offset;
        Constraints.check(this);          // run the annotations; throw if any rule is broken
    }
}
```

An annotation on its own does nothing; something has to read it and act. That something is
[`Constraints.check`](../src/main/java/warning/validation/Constraints.java), which every record calls as the last line of its constructor.

[`new FailurePage(101, 500, 0)`](../src/main/java/warning/dto/FailurePage.java) throws `IllegalArgumentException` with the message
`limit must be between 1 and 50, got 500`. So an invalid [`FailurePage`](../src/main/java/warning/dto/FailurePage.java) **cannot exist**, and no
code that receives one ever needs to check it again. That is how "reject invalid input before
querying MySQL" is guaranteed.

The constraints used:

| Constraint | Meaning | Used on |
|---|---|---|
| `@Positive` | greater than 0 | every `alertId` and `deliveryId` |
| `@PositiveOrZero` | 0 or more | `offset` and all the counts |
| `@Range(min, max)` | between two bounds, inclusive | `limit` (1 to 50) |
| `@NotNull` | must be present | `channel`, `outcome`, `displayName`, `message` |
| `@NotBlank` | present and not only spaces | `errorCode`, `destination` |
| `@AssertTrue` on a method | the method must return true | rules that involve several fields |
| `@Min`, `@DurationMin` | at least this much | the settings records in `config` |

The rules per record:

| Record | Field rules | Rules across fields (`@AssertTrue`) |
|---|---|---|
| [`DispatchRequest`](../src/main/java/warning/dto/DispatchRequest.java) | `alertId` positive | |
| [`FailurePage`](../src/main/java/warning/dto/FailurePage.java) | `alertId` positive; `limit` 1 to 50; `offset` 0 or more | |
| [`DispatchResult`](../src/main/java/warning/dto/DispatchResult.java) | `alertId` positive; `outcome` present; counts 0 or more | `attempted = sent + failed`; only `PROCESSED` has attempts, and it has at least one |
| [`ChannelSummary`](../src/main/java/warning/dto/ChannelSummary.java) | `channel` present; counts 0 or more | `total = pending + sent + failed` |
| [`FailedDelivery`](../src/main/java/warning/dto/FailedDelivery.java) | `deliveryId` positive; `displayName` and `channel` present; `errorCode` not blank | |
| [`PendingDelivery`](../src/main/java/warning/dao/PendingDelivery.java) (internal) | `deliveryId` positive; `channel` and `message` present; `destination` not blank | |

A rule that needs more than one field cannot sit on a single field, so it is a small private
method marked `@AssertTrue`:

```java
@AssertTrue(message = "attempted must equal sent plus failed")
private boolean isAttemptedTheSumOfSentAndFailed() {
    return attempted == sent + failed;
}
```

One value is not a record: `summary(long alertId)` takes a bare number. It is checked by
[`AlertIds.requirePositive`](../src/main/java/warning/dto/AlertIds.java), which gives the same message as the annotation.

**Under the hood.**

- **Specification and implementation.** Bean Validation (the `jakarta.validation` package) is only
  a specification: the annotations and a `Validator` interface. The library that does the work is
  **Hibernate Validator**, brought in by `spring-boot-starter-validation`. Despite the name it has
  nothing to do with the Hibernate database library.
- **What `check` does.** It calls `validator.validate(object)`, which uses reflection to read each
  constraint and test the field's value, and returns a set of `ConstraintViolation` objects: one per
  broken rule, each with the field name, the message and the offending value. If the set is empty
  the object is valid. Otherwise `check` picks the violation of the first field in declaration
  order and throws `IllegalArgumentException` built from it. A cross-field rule is reported only
  when every single field is valid.
- **Why an explicit constructor and not a compact one.** A record's *compact* constructor
  (`public FailurePage { ... }`) runs **before** the fields are assigned, so the validator would
  see zeros. The explicit form assigns the fields first and validates last.
- **Why validate in the constructor at all.** The more common Spring style is to put `@Valid` on a
  controller parameter and let the framework validate. That protects only requests that come
  through that controller. A record built with `new` in a test, by the command-line runner, or by
  the DAO's row mapper would never be checked. Calling the validator from the constructor keeps
  the rule "an invalid object cannot exist" for every caller, while the rules themselves stay
  declarative.
- **Messages are fixed text.** Each constraint here sets its own `message`. The library's default
  messages are translated according to the machine's language, which would make the HTTP error
  bodies differ from one computer to another.
- **The `Validator` is created once** (a `static final` field) and is thread-safe, so worker
  threads and request threads share it.
- **The private `@AssertTrue` methods are not part of the JSON.** The HTTP layer's JSON writer
  only looks at public accessors.
- **Cost.** A reflective check per object, a few microseconds. That includes every pending row
  loaded for a dispatch.

## 6.3 Named constructors (static factory methods)

```java
DispatchResult.busy(101)               // BUSY, 0, 0, 0
DispatchResult.noWork(101)             // NO_WORK, 0, 0, 0
DispatchResult.processed(101, 6, 2)    // PROCESSED, attempted 8, sent 6, failed 2
```

These read better than [`new DispatchResult(101, DispatchOutcome.BUSY, 0, 0, 0)`](../src/main/java/warning/dto/DispatchResult.java) and cannot be
filled in wrongly.

## 6.4 Two models on purpose

There are two objects that describe a delivery, and they are deliberately different:

| | [`PendingDelivery`](../src/main/java/warning/dao/PendingDelivery.java) | [`FailedDelivery`](../src/main/java/warning/dto/FailedDelivery.java) |
|---|---|---|
| Package | `dao` (internal) | `dto` (returned to callers) |
| Has the phone or email? | yes, the worker needs it | **no** |
| Has the message? | yes | **no** |
| Leaves the service? | never | yes |

The brief says: "Exclude raw destinations, messages and internal persistence fields." Because the
returned type has no field for a phone number, a phone number cannot be returned, even by mistake.
Privacy is enforced by the shape of the type, not by remembering to be careful.

### Check yourself

1. What happens on [`new DispatchRequest(-5)`](../src/main/java/warning/dto/DispatchRequest.java)?
2. Why can `failures` never return a phone number?

Answers: (1) `IllegalArgumentException`, before any service or database code runs. (2) The SQL does
not select it and [`FailedDelivery`](../src/main/java/warning/dto/FailedDelivery.java) has no field for it.

---

# Part 7. Caching

## 7.1 What a cache is

**In plain words.** A cache remembers the answer to a question so that the question need not be
asked again.

**Picture it.** You look up a friend's phone number once and then remember it. That saves time,
until the friend changes number. Then your memory is *stale*: wrong, but you do not know it.

That is the real difficulty with caches. Storing is easy. Knowing **when the stored answer has
become wrong** is hard. This is called *invalidation*.

Three more words:

| Word | Meaning |
|---|---|
| Hit / miss | the answer was in the cache / it was not, so the real source was asked |
| Eviction | throwing an entry out to make room when the cache is full |
| TTL (time to live) | how long an entry is kept before it is thrown away regardless |

## 7.2 What this project caches, and what it refuses to cache

Every operation starts by asking "does this alert exist?". That is one query on every call, and
the answer almost never changes. So that one fact is cached.

| Decision | Reason |
|---|---|
| Cache "alert N exists" | asked on every call; lets `BUSY` be answered with no query at all |
| Cache only "yes", never "no" | an alert that does not exist now may be created a second later; a remembered "no" would hide it |
| Never cache counts or failure lists | they change while a dispatch runs; a wrong report is worse than a slightly slower one |
| At most 10,000 IDs | a limit, so memory cannot grow for ever; when full, the entries least likely to be used again are evicted |
| Forget after 10 minutes | if an alert were deleted outside the application, the stale "yes" lasts at most 10 minutes |

The lesson for any cache: **cache what is read often and changes rarely, and decide in advance how
wrong you are willing to be, and for how long.**

## 7.3 How it is built: the decorator

**In plain words.** A decorator is a wrapper. It has the same interface as the thing it wraps,
passes calls through, and adds something extra on the way.

**Picture it.** A phone case. The phone still works exactly as before, through the case; the case
adds protection. You can remove it and nothing else changes.

**In this project.** [`CachingDeliveryDao`](../src/main/java/warning/dao/CachingDeliveryDao.java) implements [`DeliveryDao`](../src/main/java/warning/dao/DeliveryDao.java) and wraps another [`DeliveryDao`](../src/main/java/warning/dao/DeliveryDao.java):

```java
public boolean alertExists(long alertId) {
    if (knownAlerts.get(alertId) != null) {
        return true;                              // hit: no query
    }
    boolean exists = delegate.alertExists(alertId);   // miss: ask the real DAO
    if (exists) {
        knownAlerts.put(alertId, Boolean.TRUE);       // remember only a "yes"
    }
    return exists;
}
```

```mermaid
flowchart TD
    a["alertExists(id)"] --> b{"Is the id in the cache?"}
    b -- "yes: a hit" --> t["return true, no query"]
    b -- "no: a miss" --> q["JdbcDeliveryDao: SELECT 1 FROM alerts WHERE id = ?"]
    q --> e{"Row found?"}
    e -- "yes" --> p["put the id in the cache"]
    p --> t2["return true"]
    e -- "no" --> f["return false, cache nothing"]
```

The other four methods just call `delegate`. [`DeliveryService`](../src/main/java/warning/service/DeliveryService.java) and [`JdbcDeliveryDao`](../src/main/java/warning/dao/JdbcDeliveryDao.java) were not
changed at all to add caching. The cache can be removed by changing one line of wiring.

Where the entries are kept: in a Spring `Cache` object, which [`DeliveryConfig`](../src/main/java/warning/config/DeliveryConfig.java) builds with the
Caffeine library (size limit, eviction and expiry). The decorator itself contains no policy. The
two settings are `warning.cache.known-alerts.max-entries` and
`warning.cache.known-alerts.time-to-live`.

**Under the hood.**

- **Eviction policy.** Caffeine does not use plain "least recently used". Its policy is *Window
  TinyLFU*: it keeps a compact estimate of how *often* each key is asked for as well as how
  *recently*, and evicts the entry least likely to be needed again. The eviction work is batched and done in the background.
- **Expiry.** `expireAfterWrite(10 minutes)` counts from when the entry was stored. An expired
  entry is treated as absent on the next read.
- **The check-then-put is not atomic, on purpose.** Two threads that both miss will both run the
  query and both put `true`. The result is the same either way, so making it atomic would add
  locking for no benefit. (Compare 3.2: a race only matters when the outcomes differ.)
- **This is the cache-aside pattern**: the code looks in the cache, falls back to the database, and
  fills the cache itself. The alternative, Spring's `@Cacheable` annotation, does the same through
  a proxy. The explicit version was chosen so that "remember only a yes" is an `if` in plain code
  that a unit test can run without Spring.
- **Scope.** The cache lives in one JVM's memory. With several instances each would have its own,
  which is acceptable for a fact that only ever goes from "no" to "yes".

### Check yourself

1. Why is "alert 999 does not exist" not cached?
2. Why is the summary not cached?

Answers: (1) It might be created later, and the cache would keep saying "no". (2) The counts change
during a dispatch; a cached summary would be wrong.

---

# Part 8. Spring

## 8.1 What Spring is for

**In plain words.** A program is many objects that need each other: the service needs a DAO, the
DAO needs a `JdbcTemplate`, which needs a connection pool, which needs a URL and a password.
Somebody has to create them all in the right order and hand each one to whoever needs it. Spring
does that. It also supplies ready-made parts (connection pool, transactions, security).

**Picture it.** A stage manager. The actors (your classes) only act. The stage manager makes sure
everyone is in place, has their props, and leaves the stage in the right order.

Vocabulary:

| Word | Meaning |
|---|---|
| Bean | an object that Spring creates and looks after |
| Container (application context) | the place where Spring keeps all the beans |
| Configuration class | a class that tells Spring how to build beans |
| Auto-configuration | Spring Boot building common beans for you from settings |

## 8.2 `@Configuration` and `@Bean`

**Smallest example.**

```java
@Configuration
class AppConfig {
    @Bean
    Engine engine() { return new PetrolEngine(); }

    @Bean
    Car car(Engine engine) { return new Car(engine); }    // Spring passes the Engine bean in
}
```

**In this project** ([`config/DeliveryConfig.java`](../src/main/java/warning/config/DeliveryConfig.java)), read from top to bottom:

| Bean method | Builds | Needs |
|---|---|---|
| `deliveryGateway()` | [`SimulatedGateway`](../src/main/java/warning/gateway/SimulatedGateway.java) | nothing |
| `jdbcDeliveryDao(...)` | [`JdbcDeliveryDao`](../src/main/java/warning/dao/JdbcDeliveryDao.java) | `JdbcTemplate`, `TransactionTemplate` (made by Spring Boot) |
| `knownAlertsCache(...)` | the Caffeine cache | [`AlertCacheProperties`](../src/main/java/warning/config/AlertCacheProperties.java) |
| `deliveryDao(...)` | [`CachingDeliveryDao`](../src/main/java/warning/dao/CachingDeliveryDao.java) | the JDBC DAO and the cache |
| `deliveryService(...)` | [`DeliveryService`](../src/main/java/warning/service/DeliveryService.java) | the DAO, the gateway, [`DispatchProperties`](../src/main/java/warning/config/DispatchProperties.java) |

```mermaid
flowchart LR
    props["application.properties"] --> dp["DispatchProperties"]
    props --> cp["AlertCacheProperties"]
    props --> ds["DataSource: HikariCP"]
    ds --> jt["JdbcTemplate"]
    ds --> tt["TransactionTemplate"]
    jt --> jdao["JdbcDeliveryDao"]
    tt --> jdao
    cp --> cache["Cache: Caffeine"]
    jdao --> cdao["CachingDeliveryDao"]
    cache --> cdao
    gw["SimulatedGateway"] --> svc["DeliveryService"]
    cdao --> svc
    dp --> svc
    svc --> proxy["Security proxy"]
    proxy --> runner["DispatchRunner"]
    proxy --> ctl["DeliveryController"]
```

An arrow means "is needed to build". Spring reads the graph and creates the beans from left to
right; at shutdown it destroys them from right to left.

This is dependency injection (2.6) done by a framework. Notice that [`DeliveryService`](../src/main/java/warning/service/DeliveryService.java), the DAOs and
the DTOs contain **no Spring annotations**. All the wiring is in this one file, and the classes can
be built with plain `new` in tests.

Three annotations you will be asked about:

- [`@ConditionalOnMissingBean(DeliveryGateway.class)`](../src/main/java/warning/gateway/DeliveryGateway.java): "build the simulator only if nobody has
  provided another gateway". A real gateway can be added without editing this file.
- `@Primary`: there are two beans of type [`DeliveryDao`](../src/main/java/warning/dao/DeliveryDao.java) (the JDBC one and the caching one). When
  something asks for "a [`DeliveryDao`](../src/main/java/warning/dao/DeliveryDao.java)", `@Primary` says "give them the caching one".
- `@Bean(destroyMethod = "close")`: when the application stops, call `close()` on the service.
  Spring stops beans in reverse order of dependency, so the service is closed **before** the
  connection pool, and in-flight saves still have a database.

**Under the hood.** The life of a bean:

1. **Instantiate**: Spring calls the `@Bean` method (or the constructor), resolving each parameter
   to another bean first.
2. **Post-process**: every `BeanPostProcessor` gets a chance to replace the object. This is the
   step where the security proxy is wrapped around [`DeliveryService`](../src/main/java/warning/service/DeliveryService.java).
3. **In use**: by default a bean is a **singleton**: one instance for the whole application. That is
   exactly the "one shared service instance" the brief requires, and it is why the service must be
   thread-safe.
4. **Destroy**: at shutdown the destroy method is called, in reverse dependency order.

`DataSource`, `JdbcTemplate` and `TransactionTemplate` do not appear in [`DeliveryConfig`](../src/main/java/warning/config/DeliveryConfig.java). Spring
Boot's **auto-configuration** creates them because the JDBC starter is on the classpath and
`spring.datasource.*` is set.

## 8.3 Settings: `application.properties` and typed properties

**In plain words.** Values that may differ between machines (database URL, passwords, limits) are
kept out of the code, in [`src/main/resources/application.properties`](../src/main/resources/application.properties), and can be overridden by
environment variables.

```properties
warning.dispatch.max-concurrent-calls=4
spring.datasource.url=${WARNING_DB_URL:jdbc:mysql://localhost:3306/public_warning}
```

`${NAME:default}` means "use the environment variable `NAME`, or this default if it is not set".

Spring can load a group of settings into a small object. Here that is a record:

```java
@ConfigurationProperties("warning.dispatch")
public record DispatchProperties(
        @Min(value = 1, message = "must be at least 1") int maxConcurrentCalls,
        @NotNull @DurationMin(seconds = 0, message = Constraints.NOT_NEGATIVE) Duration shutdownTimeout) {

    public DispatchProperties(@DefaultValue("4") int maxConcurrentCalls,
                              @DefaultValue("30s") Duration shutdownTimeout) {
        this.maxConcurrentCalls = maxConcurrentCalls;
        this.shutdownTimeout = shutdownTimeout;
        Constraints.check(this);
    }
}
```

The rules are the same kind of constraint annotations as on the DTOs (6.2). `@DefaultValue` says
what to use when the setting is absent.

The benefit: a wrong setting (a worker limit of 0) stops the application **at startup**, with
`maxConcurrentCalls must be at least 1, got 0` in the error, rather than failing at the first
dispatch. Fail fast again (6.2).

**Under the hood.**

- **Relaxed binding.** The property `warning.dispatch.max-concurrent-calls` is matched to the
  record component `maxConcurrentCalls`; kebab-case in files, camelCase in Java.
- **Type conversion.** `30s` and `10m` become `java.time.Duration` values automatically.
- **Constructor binding.** For a record, Spring calls the canonical constructor with the bound
  values, and that constructor ends with `Constraints.check(this)`, so the constraints on the
  settings (`@Min(1)`, `@DurationMin`) are checked during startup. A failure there aborts the
  application before it accepts any work.
- **Precedence.** A value from an environment variable or the command line overrides the one in
  [`application.properties`](../src/main/resources/application.properties). That is how the passwords are supplied without being written in a file.

## 8.4 Proxies

**In plain words.** A proxy is a stand-in object with the same interface as the real one. Callers
talk to the proxy; the proxy does something extra and then passes the call on to the real object.

**Picture it.** A receptionist. You ask to see the manager. The receptionist first checks that you
have an appointment, and only then lets you through.

**In this project.** Spring wraps [`DeliveryService`](../src/main/java/warning/service/DeliveryService.java) in a proxy that checks the caller's role before
every method (Part 9). The caller holds a [`DeliveryOperations`](../src/main/java/warning/service/DeliveryOperations.java) reference and does not know there is
a proxy in between.

Because the proxy is built from the **interface**, code must ask for [`DeliveryOperations`](../src/main/java/warning/service/DeliveryOperations.java), not
[`DeliveryService`](../src/main/java/warning/service/DeliveryService.java). That is the setting `spring.aop.proxy-target-class=false`, and it lets
[`DeliveryService`](../src/main/java/warning/service/DeliveryService.java) stay a `final` class.

**Decorator or proxy?** They look alike: both wrap an object behind its own interface. A decorator
*adds a feature* (the cache). A proxy *controls access* (the role check).

**Under the hood.** Spring can build a proxy in two ways:

| | JDK dynamic proxy | CGLIB proxy |
|---|---|---|
| How | generates a class at run time that implements the bean's **interfaces** | generates a **subclass** of the bean's class |
| Needs | at least one interface | a class that is not `final` |
| Injectable as | the interface only | the class or its interfaces |
| Used here | yes (`spring.aop.proxy-target-class=false`) | no |

A JDK proxy forwards every call to an `InvocationHandler`. Spring's handler runs a chain of
*interceptors* (here, the one that evaluates `@PreAuthorize`) and then calls the real method on the
real object.

A known trap with any proxy: a method that calls another method **on `this`** bypasses the proxy,
so annotations on the second method are ignored. It cannot happen here, because the three secured
methods do not call each other.

## 8.5 The web layer: controllers

The brief says no web API is required. One was added as an extra, like security (Part 9), so that
another program can call the three operations and not only Java code in the same process.

**In plain words.** A controller is a class whose methods run when an HTTP request arrives. It
takes values out of the request, calls the service, and whatever it returns is sent back as the
response. It holds no business rules of its own.

**Picture it.** An interpreter at a counter. Outside, people speak HTTP; inside, the staff speak
Java. The interpreter translates in both directions and decides nothing.

Vocabulary:

| Word | Meaning |
|---|---|
| HTTP request | a message from a client: a method (`GET`, `POST`), a path (`/alerts/101/summary`) and headers |
| `GET` | "show me something"; must change nothing, so it is safe to repeat |
| `POST` | "do something"; may change data |
| Status code | a three-digit number that says how it went: 200 fine, 4xx the caller's mistake, 5xx the server's |
| JSON | the text format of the answer: `{"alertId": 101, "outcome": "BUSY"}` |
| Endpoint | one method and path that the program answers |

**Smallest example.**

```java
@RestController
class HelloController {
    @GetMapping("/hello/{name}")
    String hello(@PathVariable String name) {
        return "Hello " + name;
    }
}
```

`GET /hello/Asha` answers `Hello Asha`. `{name}` in the path is handed to the parameter marked
`@PathVariable`.

**In this project.** One controller, [`DeliveryController`](../src/main/java/warning/web/DeliveryController.java), with one endpoint per operation:

| Request | Calls | Answers |
|---|---|---|
| `POST /alerts/{alertId}/dispatch` | `dispatch(new DispatchRequest(alertId))` | one `DispatchResult` |
| `GET /alerts/{alertId}/summary` | `summary(alertId)` | a list of `ChannelSummary` |
| `GET /alerts/{alertId}/failures?limit=2&offset=0` | `failures(new FailurePage(alertId, limit, offset))` | a list of `FailedDelivery` |

Without `limit` and `offset`, the failures endpoint returns the first page at the largest size (50).
None of the three reads a request body. The alert always comes from the address, so a body sent
with a dispatch is ignored, even one that names a different alert.

```java
@PostMapping("/dispatch")
public DispatchResult dispatch(@PathVariable long alertId) {
    return deliveries.dispatch(new DispatchRequest(alertId));
}
```

Four decisions to notice:

- **Dispatch is a `POST`.** It sends messages and changes rows. A `GET` may be repeated or fetched
  in advance by browsers and proxies, so it must never do that.
- **`BUSY` and `NO_WORK` answer 200.** They are results the caller asked about, not errors. The
  `outcome` field says which one it was.
- **The controller holds the secured service.** `deliveries` is a [`DeliveryOperations`](../src/main/java/warning/service/DeliveryOperations.java), which is the
  security proxy (8.4). A request over HTTP passes the same role check as any other caller.
- **Validation is not repeated.** Building the `DispatchRequest` or `FailurePage` runs the checks
  from 6.2. The controller has no `if` of its own.

When something goes wrong, [`ApiExceptionHandler`](../src/main/java/warning/web/ApiExceptionHandler.java) chooses the status code and writes a small JSON body
([`ApiError`](../src/main/java/warning/web/ApiError.java)):

| Situation | Raised by | Status |
|---|---|---|
| alert ID 0, limit 51, negative offset | `IllegalArgumentException` from the DTO | 400 Bad Request |
| `/alerts/abc/summary` | Spring, converting `abc` to a number | 400 Bad Request |
| the alert does not exist | `AlertNotFoundException` | 404 Not Found |
| an address that is not one of the three, such as `/alerts/101` or `/alerts/101/unknown` | Spring MVC | 404 Not Found, after sign-in; 401 without one |
| an unexpected worker failure during dispatch | `DispatchFailedException` | 500, with the counts recorded so far |
| the database is lost during dispatch | `DispatchFailedException` caused by a database outage | 503, with the counts recorded so far |
| the database cannot be reached, or times out | Spring's database-outage exceptions | 503 Service Unavailable |
| the request arrives while the program is shutting down | `ServiceClosedException` | 503 Service Unavailable |
| no password, or a wrong one | Spring Security (9.4) | 401 Unauthorized |
| signed in, but the role is not enough | Spring Security (9.4) | 403 Forbidden |
| `GET` on the dispatch address | Spring MVC | 405 Method Not Allowed |

```json
{"status": 404, "error": "Not Found", "message": "Alert 999 does not exist"}
```

500 and 503 say different things to the caller. 500 means "something is wrong in here; trying
again will not help". 503 means "not right now; try again later". Only two situations earn a 503:
the database is away, or the program is shutting down. Any other database error (wrong SQL, a
broken constraint) is a bug, so it stays a 500 and is not dressed up as an outage.

One request, start to finish:

```mermaid
sequenceDiagram
    participant C as HTTP client
    participant F as Security filter chain
    participant D as DispatcherServlet
    participant Ctl as DeliveryController
    participant P as Security proxy
    participant S as DeliveryService
    C->>F: POST /alerts/101/dispatch with username and password
    F->>D: signed in, pass the request on
    D->>Ctl: dispatch(101)
    Ctl->>P: dispatch(new DispatchRequest(101))
    P->>S: dispatch(request), if the role allows
    S-->>P: DispatchResult
    P-->>Ctl: DispatchResult
    Ctl-->>D: DispatchResult
    D-->>C: 200 with the result as JSON
```

**Two ways to start.** [`Application`](../src/main/java/warning/Application.java) looks at its arguments:

| Started with | What happens |
|---|---|
| no arguments | the web server starts on port 8080 and the program keeps running until it is stopped |
| an alert ID, such as `101` | no web server is started; [`DispatchRunner`](../src/main/java/warning/DispatchRunner.java) does one dispatch and the program ends |

**Under the hood.**

- **Embedded Tomcat.** `spring-boot-starter-web` puts a web server inside the program; there is
  nothing to install. Tomcat has its own pool of request threads (up to 200 by default). They are
  not the 4 delivery workers: a request thread plays the part of "the caller" in Part 3 and waits
  for the batch.
- **`DispatcherServlet`.** Every request arrives at this one Spring class. It matches the method
  and path against the `@GetMapping` and `@PostMapping` annotations and calls that method.
- **Conversion.** `@PathVariable long alertId` and `@RequestParam int limit` are converted from
  text. Text that is not a number raises `MethodArgumentTypeMismatchException` before the
  controller method runs.
- **JSON.** Spring hands the returned record to the Jackson library, which writes one JSON field
  per record component and an enum as its name. The DTOs carry no JSON annotations and do not know
  they are being serialised. `FailedDelivery` has no destination field, so no code change in the
  controller could leak one (6.4).
- **Which exceptions mean "outage".** Spring translates every JDBC error into its own exception
  family (4.4). Three members mean the database is away or too slow:
  `DataAccessResourceFailureException` (no connection, or a lost one),
  `TransientDataAccessException` (a query or lock timeout) and `CannotCreateTransactionException`
  (a transaction could not get a connection). The handler matches those and nothing wider.
- **The 503 body is a fixed sentence.** The real exception names the host, port and driver. That
  goes to the log; the caller gets "The database is unavailable; try again later".
- **A 503 after a partial dispatch needs care.** If the database is lost between a gateway call and
  its save, that message was sent but its row is still `PENDING`, so a retry sends it again. This
  is the "sent but not saved" gap in 12.2, now visible to an HTTP caller.
- **How long the caller waits.** If the database was never reachable, the answer comes in about a
  second. If it disappears while the program is running, a request first waits for the connection
  pool to give up (HikariCP's `connection-timeout`, 30 seconds by default).
- **`@RestControllerAdvice`.** Its `@ExceptionHandler` methods apply to every controller. There is
  deliberately no catch-all handler for `Exception`: security exceptions must travel on to Spring
  Security, which turns them into 401 and 403.
- **The request stays open during a dispatch.** The brief asks for synchronous operations, so the
  answer is sent when the batch has finished. A system with very large batches would answer
  "accepted" at once and let the client ask for the result later.
- **Shutdown.** When the program is stopped, Tomcat first stops taking new requests and lets
  running ones finish (Spring Boot's default since 3.4), then Spring closes the service (3.10).
- **Command-line mode.** `WebApplicationType.NONE` tells Spring Boot not to start Tomcat. The
  controller is still created as an ordinary bean, but nothing ever calls it.

### Check yourself

1. Which file would you open to see how the service gets its DAO?
2. What does `@Primary` solve here?
3. Why must code inject [`DeliveryOperations`](../src/main/java/warning/service/DeliveryOperations.java) and not [`DeliveryService`](../src/main/java/warning/service/DeliveryService.java)?
4. Why is dispatch a `POST`, and why does `BUSY` answer 200?

Answers: (1) [`config/DeliveryConfig.java`](../src/main/java/warning/config/DeliveryConfig.java). (2) Two beans have the type [`DeliveryDao`](../src/main/java/warning/dao/DeliveryDao.java); it picks the
caching one as the default. (3) The security proxy is created from the interface, so the proxy is a
[`DeliveryOperations`](../src/main/java/warning/service/DeliveryOperations.java) but not a [`DeliveryService`](../src/main/java/warning/service/DeliveryService.java). (4) It changes data, and a `GET` must be safe to
repeat. `BUSY` is a result of the request, not a failure of it.

---

# Part 9. Security

The brief does not ask for security. It was added as an extra and is noted as a trade-off in the
README.

## 9.1 Two different questions

| | Question | Picture it | In this project |
|---|---|---|---|
| **Authentication** | Who are you? | showing your ID card at the gate | username and password |
| **Authorisation** | What are you allowed to do? | your card opens some doors and not others | roles |

Two accounts and two roles:

| Account | Role | May dispatch | May read reports |
|---|---|---|---|
| `operator` | `OPERATOR` | yes | yes |
| `viewer` | `VIEWER` | no | yes |

## 9.2 Password hashing

**In plain words.** Never keep passwords as they are. Keep a *hash*: a scrambled form that cannot
be turned back into the password. To check a login, hash what was typed and compare the hashes.

**Picture it.** A fingerprint. You can check that a finger matches a print, but you cannot rebuild
the person from the print.

This project uses **BCrypt**, which has two useful properties:

- It is **salted**: random data is mixed in, so two users with the same password get different
  hashes.
- It is **deliberately slow**, so guessing millions of passwords takes a very long time.

The two passwords come from environment variables and have **no default**. If they are missing, the
application refuses to start. There is no built-in password that someone might forget to change.

**Under the hood.** A BCrypt hash looks like this (60 characters):

```
$2a$10$N9qo8uLOickgx2ZMRZoMyeIjZAgcfl7p92ldGxad68LJZdL17lhWy
```

| Part | Meaning |
|---|---|
| `$2a$` | algorithm version |
| `10$` | cost factor: 2^10 = 1,024 rounds |
| next 22 characters | the salt |
| last 31 characters | the hash itself |

- The salt is stored inside the hash string, so no separate column is needed.
- `BCryptPasswordEncoder` uses cost 10 by default. Each +1 doubles the work. The cost is chosen so
  that one check takes a noticeable fraction of a second: nothing to one login, ruinous to someone
  trying billions of guesses.
- `matches(raw, stored)` re-hashes the typed password with the stored salt and cost, and compares.
  The original password is never recovered.
- General-purpose hashes such as SHA-256 are designed to be *fast*, which is exactly the wrong
  property for passwords.

## 9.3 Method security

A web application often checks permissions on web addresses. This project places the check on
the service's methods instead, so one rule covers every caller: the HTTP controller, the
command-line runner and the tests.

```java
public interface DeliveryOperations {
    @PreAuthorize(Roles.MAY_DISPATCH)  DispatchResult dispatch(DispatchRequest request);
    @PreAuthorize(Roles.MAY_READ)      List<ChannelSummary> summary(long alertId);
    @PreAuthorize(Roles.MAY_READ)      List<FailedDelivery> failures(FailurePage request);
}
```

`@PreAuthorize` means "check this *before* running the method". The proxy from 8.4 does the
checking. If the caller lacks the role, it throws `AccessDeniedException` and the real method never
runs: no query, no gateway call.

How does the proxy know who is calling? After a successful login, the result is stored in the
`SecurityContext`, which is attached to the **current thread**. The check happens on the caller's
thread, before any work is handed to the pool. The worker threads never go through the proxy, so
they need no login.

The command-line runner ([`DispatchRunner`](../src/main/java/warning/DispatchRunner.java)) signs in with the configured account, runs the
operations, and clears the context in a `finally`.

```mermaid
sequenceDiagram
    participant R as DispatchRunner
    participant AM as AuthenticationManager
    participant Ctx as SecurityContext of this thread
    participant P as Security proxy
    participant S as DeliveryService
    R->>AM: authenticate(username, password)
    AM-->>R: Authentication with ROLE_OPERATOR
    R->>Ctx: store the Authentication
    R->>P: dispatch(request)
    P->>Ctx: who is calling
    alt caller has the OPERATOR role
        P->>S: dispatch(request)
        S-->>P: DispatchResult
        P-->>R: DispatchResult
    else caller lacks the role
        P-->>R: AccessDeniedException
    end
    R->>Ctx: clear
```

**Under the hood.**

- `hasRole('OPERATOR')` is a Spring Expression Language (SpEL) expression. It is true when the
  caller has the authority `ROLE_OPERATOR`; Spring adds the `ROLE_` prefix. `User...roles("OPERATOR")`
  stores it with the same prefix.
- `SecurityContextHolder` keeps the context in a `ThreadLocal` by default. A value in a
  `ThreadLocal` is visible only to the thread that set it, which is why the worker threads have no
  login, and why the runner must clear it in a `finally` (a pooled thread would otherwise carry the
  login into its next task).
- With no login at all, the proxy throws `AuthenticationCredentialsNotFoundException`. With a
  login but the wrong role, `AccessDeniedException`.
- The two expressions are constants in [`Roles`](../src/main/java/warning/security/Roles.java), built from the role names, so a role name is
  written in exactly one place.

## 9.4 Signing in over HTTP

**In plain words.** An HTTP request arrives from outside, so nobody has signed in yet. Every
request must therefore carry a username and password. A chain of *filters* runs before the
controller, checks them, and only then lets the request through.

**Picture it.** A guard at the building's gate and a lock on each room. The guard (the filter
chain) checks that you have a valid card at all. The lock (the proxy from 9.3) checks whether
*your* card opens *this* room.

**Smallest example.**

```
curl -u viewer:the-password http://localhost:8080/alerts/101/summary
```

`-u` makes `curl` send the header `Authorization: Basic ...`. This scheme is called HTTP Basic.

**In this project.** [`HttpSecurityConfig`](../src/main/java/warning/security/HttpSecurityConfig.java) sets four rules:

| Rule | Why |
|---|---|
| every request must be authenticated | there is no public endpoint |
| HTTP Basic | the simplest scheme; it reuses the two accounts and BCrypt hashes from 9.2 |
| stateless: no session, no cookie | each request stands alone, so the server remembers nothing between requests |
| CSRF protection off | that attack rides on a browser's cookie, and there is none |

Who answers what:

| Request | Stopped by | Status |
|---|---|---|
| no password, or a wrong one | the filter chain; the controller is never reached | 401 |
| `viewer` sends `POST .../dispatch` | the proxy's `@PreAuthorize` | 403 |
| `viewer` reads a report, `operator` does anything | nobody | 200 |

The roles are still written in exactly one place, on [`DeliveryOperations`](../src/main/java/warning/service/DeliveryOperations.java). The HTTP
configuration only answers "who are you?"; "what may you do?" is unchanged from 9.3.

**Under the hood.**

- **Basic is encoding, not encryption.** The header is `username:password` in Base64, which
  anyone can decode. On a real network it must travel inside HTTPS. This project sets up no HTTPS
  (12.2).
- **The filter does what the runner does by hand.** It authenticates, puts the result in the
  thread's `SecurityContext`, lets the request run, and clears the context afterwards.
- **Stateless has a price.** With no session, the BCrypt check (deliberately slow, 9.2) runs on
  every request. Real systems usually sign in once and then send a token.
- **How a 403 travels.** The proxy throws `AccessDeniedException` inside the controller call. It
  passes up through Spring MVC untouched (8.5) to a security filter, which writes the 403.
- **Order of the checks.** The controller builds the DTO before it calls the proxy, so a viewer
  who posts a dispatch for alert 0 is told 400, not 403. Nothing is sent in either case.
- **Not loaded for the command line.** [`HttpSecurityConfig`](../src/main/java/warning/security/HttpSecurityConfig.java) is marked
  `@ConditionalOnWebApplication`, so a run with an alert ID argument (8.5) has no filter chain.

### Check yourself

1. A viewer calls `dispatch`. Is any message sent?
2. Why is a hash stored and not the password?
3. A request for `/alerts/101/summary` arrives with no password. Which status code is returned, and
   does the controller run?

Answers: (1) No. The proxy throws before the method runs. (2) So that someone who reads the stored
data cannot learn the passwords. (3) 401. The filter chain answers; the controller never runs.

---

# Part 10. The big ideas

These are names for habits you have already seen in the code above.

## 10.1 Design patterns

A design pattern is a well-known solution to a problem that keeps coming up. Knowing the name lets
you describe a design in one word.

| Pattern | The problem it solves | Picture it | Where |
|---|---|---|---|
| DAO | keep SQL in one place | the storekeeper | [`DeliveryDao`](../src/main/java/warning/dao/DeliveryDao.java), [`JdbcDeliveryDao`](../src/main/java/warning/dao/JdbcDeliveryDao.java) |
| DTO | carry data across a boundary safely | a form | the records in `dto` |
| Decorator | add a feature without changing the class | a phone case | [`CachingDeliveryDao`](../src/main/java/warning/dao/CachingDeliveryDao.java) |
| Proxy | control access to an object | a receptionist | the security proxy |
| Strategy | swap one behaviour for another | choosing bus, train or car for the same journey | [`DeliveryGateway`](../src/main/java/warning/gateway/DeliveryGateway.java): simulator or test gateway |
| Template method | reuse fixed steps, supply only what differs | a form letter with blanks | `JdbcTemplate`, `TransactionTemplate` |
| Static factory | create objects through named methods | "one large coffee" instead of listing ingredients | [`DispatchResult.busy / noWork / processed`](../src/main/java/warning/dto/DispatchResult.java) |
| Dependency injection | hand collaborators in from outside | a torch that takes batteries | every constructor |
| Thread pool | reuse a fixed team of threads | bank counters | [`DeliveryService.workers`](../src/main/java/warning/service/DeliveryService.java) |
| Future | a receipt for a result still being prepared | the food-counter number | `runBatch` |

## 10.2 SOLID

Five rules of thumb for classes that are easy to change. One letter each.

**S: Single responsibility.** A class should have one job, so it has one reason to change.

- *Picture it:* a chef cooks; a cashier takes money. If the chef also did the accounts, a tax
  change would mean retraining the chef.
- *Here:* [`DeliveryService`](../src/main/java/warning/service/DeliveryService.java) coordinates. [`JdbcDeliveryDao`](../src/main/java/warning/dao/JdbcDeliveryDao.java) owns SQL. The DTOs validate. [`Roles`](../src/main/java/warning/security/Roles.java) and
  [`SecurityConfig`](../src/main/java/warning/security/SecurityConfig.java) hold the security rules. A change to a query touches only the DAO.

**O: Open for extension, closed for modification.** Add new behaviour by adding code, not by
editing code that already works.

- *Picture it:* a power strip. You plug in a new device; you do not rewire the wall.
- *Here:* caching was added as a decorator and security as a proxy. [`DeliveryService`](../src/main/java/warning/service/DeliveryService.java) was not
  edited for either. A real SMS gateway would be a new class.

**L: Liskov substitution.** Wherever an interface is expected, any implementation must work
correctly.

- *Picture it:* any driver with a licence can drive any ordinary car; the pedals are where you
  expect.
- *Here:* [`InMemoryDeliveryDao`](../src/test/java/warning/support/InMemoryDeliveryDao.java), [`JdbcDeliveryDao`](../src/main/java/warning/dao/JdbcDeliveryDao.java) and [`CachingDeliveryDao`](../src/main/java/warning/dao/CachingDeliveryDao.java) are swapped freely. The
  service behaves the same with each. So do [`SimulatedGateway`](../src/main/java/warning/gateway/SimulatedGateway.java) and [`ControlledGateway`](../src/test/java/warning/support/ControlledGateway.java).

**I: Interface segregation.** Prefer small, focused interfaces to one big one, so that a user is
not forced to depend on methods it does not need.

- *Picture it:* a TV remote with 5 buttons you use, not 60 you do not.
- *Here:* [`DeliveryGateway`](../src/main/java/warning/gateway/DeliveryGateway.java) has one method. **This is also the weakest point of the design:**
  [`DeliveryDao`](../src/main/java/warning/dao/DeliveryDao.java) and [`DeliveryOperations`](../src/main/java/warning/service/DeliveryOperations.java) each mix reading and writing. A "reports only" user still
  sees `dispatch`. Splitting them is the textbook answer. It was not done because with only three
  operations it would add interfaces without adding a user that needs just one half. Say this
  openly if asked.

**D: Dependency inversion.** Depend on interfaces, not on concrete classes.

- *Picture it:* the wall socket from 2.1.
- *Here:* the service depends on [`DeliveryDao`](../src/main/java/warning/dao/DeliveryDao.java) and [`DeliveryGateway`](../src/main/java/warning/gateway/DeliveryGateway.java), never on [`JdbcDeliveryDao`](../src/main/java/warning/dao/JdbcDeliveryDao.java) or
  [`SimulatedGateway`](../src/main/java/warning/gateway/SimulatedGateway.java). The decorator depends on Spring's `Cache` interface, not on Caffeine.

## 10.3 CAP theorem

**First, when it applies.** CAP is about *distributed* systems: data kept on several machines that
talk over a network.

**The three letters:**

| Letter | Means |
|---|---|
| **C**onsistency | every machine gives the same, up-to-date answer |
| **A**vailability | every request gets an answer, even if some machines are unreachable |
| **P**artition tolerance | the system keeps working when the network between machines breaks |

**The theorem.** Networks do break, so P is not optional. When a break happens you must choose:
answer with possibly old data (**AP**), or refuse to answer until you are sure (**CP**).

**Picture it.** Two bank branches whose phone line is cut. A customer wants to withdraw at branch
B. Either branch B says "sorry, we cannot confirm your balance right now" (consistent, not
available), or it pays out and risks that the money was already withdrawn at branch A (available,
not consistent).

**In this project.**

- It runs as **one program and one database**. There are no two machines to disagree, so CAP does
  not force any choice here. Do not claim otherwise.
- The *attitude* of the design is still consistency first: a second click gets `BUSY`, not a
  "probably fine" second send. A save that cannot be confirmed raises an error.
- The one place that accepts slightly old information is the alert cache, and it is limited: only
  "exists", for at most 10 minutes.

**What would change with two copies of the program?** The guard is a set in one program's memory.
Copy A cannot see that copy B is dispatching alert 101, and both would send. The "Occupied" sign
would have to move somewhere both can see: the database. For example a `claimed_by` column, or
`SELECT ... FOR UPDATE SKIP LOCKED` to hand each row to only one copy. For a public warning the
right choice would remain CP: better to refuse and retry than to warn people twice or to report a
warning as sent when it was not.

```mermaid
sequenceDiagram
    participant A as Instance A
    participant DB as MySQL
    participant B as Instance B
    A->>A: activeAlerts.add(101) returns true
    B->>B: activeAlerts.add(101) returns true
    A->>DB: findPending(101)
    DB-->>A: 8 rows
    B->>DB: findPending(101)
    DB-->>B: the same 8 rows
    Note over A,B: both send all 8, so every recipient is warned twice
```

**Under the hood.** A database-side claim would look like this, and works for any number of
instances because MySQL is the one place they all share:

```sql
-- each instance claims a batch of rows; a row can be claimed by only one transaction
SELECT id FROM deliveries
 WHERE alert_id = ? AND status = 'PENDING'
 ORDER BY id LIMIT 100
 FOR UPDATE SKIP LOCKED;
```

`FOR UPDATE` locks the rows it returns; `SKIP LOCKED` makes a second instance pass over rows that
are already locked instead of waiting. The catch is the one from 4.7: the lock lasts only as long
as the transaction, and the transaction must not span the gateway call. So in practice the claim is
written into a column (`claimed_by`, `claimed_at`) and committed, and a timeout releases claims
whose owner died.

One more term: an **idempotent** operation is one that is safe to repeat. Sending an SMS is not: do
it twice and the person gets two messages. Real gateways solve this by accepting an *idempotency
key*, a unique ID per message, and ignoring repeats. This project has none; see the gaps below.

### Check yourself

1. Is [`CachingDeliveryDao`](../src/main/java/warning/dao/CachingDeliveryDao.java) a decorator or a proxy, and why?
2. Which SOLID letter does "the service only knows the [`DeliveryDao`](../src/main/java/warning/dao/DeliveryDao.java) interface" illustrate?
3. Does CAP force a trade-off in this project as built?

Answers: (1) Decorator: it adds a feature (remembering) rather than controlling access. (2) D,
dependency inversion. (3) No. There is one program and one database, so there is no partition.

---

# Part 11. The tests

110 tests, run with one command: `./mvnw test` (on Windows, `mvnw.cmd test`). Maven reports 219,
because the race tests repeat. Results are in [`docs/TEST-REPORT.md`](TEST-REPORT.md).

| Test class | Tests | Needs | What it proves |
|---|---|---|---|
| [`service/DispatchConcurrencyTest`](../src/test/java/warning/service/DispatchConcurrencyTest.java) | 13 | nothing | the threading rules |
| [`service/DispatchRaceTest`](../src/test/java/warning/service/DispatchRaceTest.java) | 10 (106 with repeats) | nothing | simultaneous clicks, and a second click at each stage of a run |
| [`mysql/MySqlConcurrencyTest`](../src/test/java/warning/mysql/MySqlConcurrencyTest.java) | 7 (20 with repeats) | MySQL | connections, row locks, competing writers, two instances, a killed process, a large batch |
| [`service/DispatchLoadTest`](../src/test/java/warning/service/DispatchLoadTest.java) | 2 | nothing | large batches, many callers, long series of runs |
| [`mysql/MySqlDispatchTest`](../src/test/java/warning/mysql/MySqlDispatchTest.java) | 10 | MySQL | the SQL, the mapping, the brief's numbers |
| [`security/SecurityIntegrationTest`](../src/test/java/warning/security/SecurityIntegrationTest.java) | 9 | MySQL and Spring | who may call what |
| [`web/DeliveryControllerTest`](../src/test/java/warning/web/DeliveryControllerTest.java) | 19 | MySQL and Spring | the HTTP API: addresses, status codes, JSON, sign-in, edge cases |
| [`web/DeliveryControllerFaultTest`](../src/test/java/warning/web/DeliveryControllerFaultTest.java) | 6 | MySQL and Spring | the HTTP API when a dispatch fails (500) or overlaps (`BUSY`) |
| [`web/ServiceUnavailableTest`](../src/test/java/warning/web/ServiceUnavailableTest.java) | 9 | nothing | the 503 answers: closed service, database outage |
| [`dao/CachingDeliveryDaoTest`](../src/test/java/warning/dao/CachingDeliveryDaoTest.java) | 7 | nothing | the cache |
| [`dto/DtoValidationTest`](../src/test/java/warning/dto/DtoValidationTest.java) | 16 | nothing | validation, error messages and exact fields |
| [`config/PropertiesTest`](../src/test/java/warning/config/PropertiesTest.java) | 2 | nothing | settings are checked |

## 11.1 Fakes

**In plain words.** A *fake* is a simple working stand-in for something slow or hard to control.

- [`InMemoryDeliveryDao`](../src/test/java/warning/support/InMemoryDeliveryDao.java) keeps deliveries in a map instead of MySQL. It can also be told "fail when
  saving delivery 1004", which a real database cannot easily be told.
- [`ControlledGateway`](../src/test/java/warning/support/ControlledGateway.java) behaves like the simulator but can **hold calls open** until the test lets
  them go, and it counts everything.

These are possible only because the service receives its DAO and gateway through interfaces (2.1,
2.6).

## 11.2 Why not `Thread.sleep`

The obvious way to test "four calls overlap" is: start the dispatch, sleep 100 ms, look. That is
bad twice over. On a slow machine 100 ms is not enough and the test fails for no reason (a *flaky*
test). And if you make the sleep long enough to be safe, the tests become slow.

The right way is to make threads **signal** each other.

## 11.3 Two signalling tools

**`CountDownLatch`: a gate.**

- *Picture it:* the starting gate at a race. Runners wait behind it. When it opens, all go.
- `gate.await()` waits. `gate.countDown()` opens it.
- *In the test:* every gateway call waits at the gate. The calls are therefore frozen "in
  progress" for as long as the test wants.

**`Semaphore`: a counter of permits.**

- *Picture it:* a bowl of tokens. Each call drops a token in as it enters. The test takes 4 tokens
  out; if only 3 are there, it waits (up to a limit) for the fourth.
- *In the test:* this is how the test **knows** that 4 calls are inside the gateway, without
  guessing how long that takes.

**Bounded wait** means every wait has a time limit, for example "wait up to 10 seconds". If the
code has a bug, the test fails with a clear message. It never hangs for ever.

## 11.4 The overlap test, step by step

`callsOverlapUpToTheLimitAndASecondDispatchIsBusy`, in [`DispatchConcurrencyTest`](../src/test/java/warning/service/DispatchConcurrencyTest.java):

| Step | What the test does | What it proves |
|---|---|---|
| 1 | Builds the service with limit 4 and a gateway that holds every call | |
| 2 | Starts `dispatch(101)` on another thread | |
| 3 | Waits until 4 calls have entered the gateway | calls really overlap, up to the limit |
| 4 | Checks 4 are in flight and that no 5th arrives | the limit is never exceeded |
| 5 | Calls `dispatch(101)` again, while the 4 are still held | the answer is `BUSY`, at once |
| 6 | Checks the first dispatch is still running and no extra gateway call was made | `BUSY` did nothing |
| 7 | Opens the gate | |
| 8 | The first dispatch returns `PROCESSED 8 / 6 / 2` | the result is right |
| 9 | Checks each delivery ID was called exactly once | no duplicates |
| 10 | Dispatches once more: `NO_WORK`, and still 8 calls in total | nothing is sent again |

The same test runs a second time with limit 2, which the brief asks for.

```mermaid
sequenceDiagram
    participant T as Test thread
    participant S as DeliveryService
    participant G as ControlledGateway
    T->>S: dispatch(101) on a second thread
    S->>G: 4 calls enter and wait at the latch
    G-->>T: 4 semaphore permits
    Note over T: proves 4 calls overlap and no 5th arrives
    T->>S: dispatch(101) again
    S-->>T: BUSY
    T->>G: release() opens the latch
    S->>G: the remaining 4 calls
    S-->>T: PROCESSED 8 / 6 / 2
    Note over T: each ID was called exactly once
```

## 11.5 What else is tested

- **Threading:** a batch where everything fails is still `PROCESSED`; a second alert uses free
  workers; the limit is shared between alerts; a failed save reaches the caller only after all
  tasks finish; an unexpected gateway error leaves the row `PENDING`; interrupting the caller does
  not abandon the batch; both ways of shutting down.
- **MySQL:** the tables are rebuilt from the `db/` scripts before every test, so tests cannot
  affect each other. Alert 101 before and after two runs is compared with [`expected-101.json`](../src/test/resources/expected-101.json); each
  row's stored status, error code and attempt count; both failure codes; both pages of size 2 and
  an empty third page; that SMS deliveries went to phone numbers and email deliveries to email
  addresses; that alerts 101 and 102 do not mix.
- **Security:** a caller who is not logged in is refused on all three operations; a viewer can read
  but not dispatch; an operator can do both; wrong passwords are refused; stored passwords are
  BCrypt hashes.
- **HTTP:** alert 101 over HTTP, before and after two runs, gives exactly the JSON in
  [`expected-101.json`](../src/test/resources/expected-101.json); failures are paged by `limit` and `offset`; no password or a wrong one is
  401; a viewer's dispatch is 403 and changes no row; bad input is 400; an unknown alert is 404 and
  an empty alert is not; a `GET` on the dispatch address is 405.
- **HTTP edge cases:** alert IDs at both ends of the number range and one past it; page sizes 1
  and 50, an offset past the end, values that are not numbers; input is checked before the alert is
  looked up; addresses that do not exist are 404 but still need a sign-in; every other HTTP method
  is 405; an unknown user, the other account's password, an empty password and a malformed header
  are all 401; a viewer's dispatch of an unknown alert is 403, not 404; no session or cookie is
  created; a request body is ignored.
- **HTTP failures:** a worker that fails unexpectedly gives 500 with the counts recorded so far;
  the completed rows stay saved and the failed one stays `PENDING`; the body does not reveal the
  cause; the alert is not left `BUSY`, and a retry sends only the leftover delivery; another alert
  is unaffected. An overlapping dispatch over HTTP answers 200 with `BUSY` while the reports still
  answer.
- **HTTP 503:** a closed service answers 503 on all three operations without a query or a send; an
  unreachable database answers 503 on all three, and the body reveals no connection details; bad
  input is still 400 in both cases; a database lost while outcomes are being saved gives 503 with
  the counts, keeps the other outcomes and does not leave the alert `BUSY`; a timeout is 503; a
  database error that is not an outage is *not* turned into 503.
- **Cache:** a known alert is looked up once; "no" is never remembered; a full cache evicts and
  stays within its limit; an entry is looked up again after it expires (using a fake clock, not a
  real 10-minute wait).

**Under the hood.**

- `@ParameterizedTest` with `@ValueSource(ints = {4, 2})` runs one test method once per value. That
  is how the overlap test covers both worker limits without duplicated code.
- `@Timeout` on the test classes (30 or 60 seconds) is a last line of defence: a deadlock fails the test instead
  of hanging the build.
- `@SpringBootTest` starts the whole application context. Spring caches a context and reuses it for
  every test class with the same configuration, so the two MySQL test classes pay the startup cost
  once. The HTTP test adds MockMvc, which is a different configuration, so it starts its own.
- `MockMvc` sends a request through the security filters, the controller and the error handler
  inside the test's own process. No port is opened, so the tests cannot clash with a running
  server.
- The failure tests need a gateway that misbehaves on demand. Their class declares a
  `@TestConfiguration` with a `@Primary` gateway bean, so Spring gives the service that one instead
  of the simulator, and each test tells it what to do. This is dependency injection (2.6) paying
  off: no production code was changed to make the failure testable.
- The 503 tests use no Spring context. `MockMvcBuilders.standaloneSetup` wires just the controller
  and the error handler around a real [`DeliveryService`](../src/main/java/warning/service/DeliveryService.java). For the outage, the real
  [`JdbcDeliveryDao`](../src/main/java/warning/dao/JdbcDeliveryDao.java) is pointed at a port where nothing listens, so the exceptions are the ones a
  real outage produces, not ones the test invented.
- The cache-expiry test passes Caffeine a fake `Ticker` (a clock the test controls) and advances it
  by 11 minutes. Time-dependent code should always take its clock as a dependency (2.6).
- The DTO tests use reflection (`getRecordComponents()`) to assert the *exact* list of fields, so
  adding a `destination` field to [`FailedDelivery`](../src/main/java/warning/dto/FailedDelivery.java) would fail a test.

### Check yourself

1. Why is a sleep-based concurrency test a bad idea?
2. How does the test know 4 calls are inside the gateway?

Answers: (1) It is either flaky (too short) or slow (too long). (2) Each call releases a semaphore
permit on entry, and the test waits, with a time limit, until it has collected 4.

---

# Part 12. Running it, the gaps, and the glossary

## 12.1 Running it

You need JDK 17 or newer and MySQL 8 on `localhost:3306`. Maven is optional: the project includes
the Maven wrapper, `./mvnw` (macOS, Linux) or `mvnw.cmd` (Windows), which downloads Maven on first
use. The commands below are for macOS and Linux. For the Windows equivalents, step by step, see the "On Windows" section of the [`README.md`](../README.md).

Create the database once:

```sql
CREATE DATABASE public_warning CHARACTER SET utf8mb4;
CREATE USER 'warning'@'localhost' IDENTIFIED BY 'warning';
GRANT ALL PRIVILEGES ON public_warning.* TO 'warning'@'localhost';
```

On macOS with Homebrew, this is how the original machine was set up:

| Step | Command or fact |
|---|---|
| Install | `brew install maven mysql@8.4` |
| Start MySQL, and restart it at login | `brew services start mysql@8.4` |
| Stop it | `brew services stop mysql@8.4` |
| The `mysql` client | `/opt/homebrew/opt/mysql@8.4/bin/mysql`; it is not on the default PATH |
| The root account after a Homebrew install | no password, local connections only |

Verified with MySQL 8.4.13 and Spring Boot 3.5.16. Boot 3.5 was chosen over 4.x because it runs on
Java 17 and its behaviour was confirmed by running it.

Run the tests (note: they drop and recreate the `alerts`, `recipients` and `deliveries` tables in
`public_warning` on every run):

```
./mvnw test
```

Run one dispatch by hand:

```
mysql -uwarning -pwarning public_warning < db/schema.sql
mysql -uwarning -pwarning public_warning < db/seed.sql
mysql -uwarning -pwarning public_warning < db/reporting-index.sql

export WARNING_OPERATOR_PASSWORD=choose-one WARNING_VIEWER_PASSWORD=choose-another
export WARNING_CLI_USER=operator WARNING_CLI_PASSWORD=choose-one
./mvnw -q spring-boot:run -Dspring-boot.run.arguments=101
```

What you should see:

| Run | Output |
|---|---|
| operator, first time | `PROCESSED`, attempted 8, sent 6, failed 2, and three failures listed |
| operator, second time | `NO_WORK` |
| viewer | the summary prints, then "Refused: this account may not perform that operation" |
| wrong password | "Sign-in failed for 'operator': Bad credentials" |
| alert 999 | "Refused: Alert 999 does not exist" |

Run it as an HTTP server (8.5). Start it without an alert ID; it keeps running until you press
Ctrl-C:

```
export WARNING_OPERATOR_PASSWORD=choose-one WARNING_VIEWER_PASSWORD=choose-another
./mvnw -q spring-boot:run
```

Then, in a second terminal:

```
curl -u viewer:choose-another http://localhost:8080/alerts/101/summary
curl -u operator:choose-one -X POST http://localhost:8080/alerts/101/dispatch
curl -u viewer:choose-another "http://localhost:8080/alerts/101/failures?limit=2&offset=0"
```

What you should see:

| Request | Status | Body |
|---|---|---|
| summary as `viewer` | 200 | two rows, `EMAIL` and `SMS` |
| dispatch as `operator`, first time | 200 | `{"alertId":101,"outcome":"PROCESSED","attempted":8,"sent":6,"failed":2}` |
| dispatch as `operator`, second time | 200 | `"outcome":"NO_WORK"` with zero counts |
| dispatch as `viewer` | 403 | |
| any request without `-u`, or with a wrong password | 401 | |
| failures with `limit=99` | 400 | `"message":"limit must be between 1 and 50, got 99"` |
| summary of alert 999 | 404 | `"message":"Alert 999 does not exist"` |

Settings you can change:

| Setting | Default | Meaning |
|---|---|---|
| `warning.dispatch.max-concurrent-calls` | 4 | number of workers, so the number of gateway calls at once |
| `warning.dispatch.shutdown-timeout` | 30s | how long `close()` waits before interrupting |
| `warning.cache.known-alerts.max-entries` | 10000 | how many alert IDs are remembered |
| `warning.cache.known-alerts.time-to-live` | 10m | for how long |
| `WARNING_DB_URL`, `WARNING_DB_USER`, `WARNING_DB_PASSWORD` | local database, `warning` / `warning` | database |
| `WARNING_OPERATOR_PASSWORD`, `WARNING_VIEWER_PASSWORD` | none | required to start |
| `WARNING_CLI_USER`, `WARNING_CLI_PASSWORD` | none | the account the runner logs in as |
| `WARNING_PORT` | 8080 | the port the HTTP server listens on |

## 12.2 What this project does not do

Knowing the limits is part of understanding it. A good answer in a walkthrough names them first.

| Gap | In plain words | Why it is acceptable here |
|---|---|---|
| Sent but not saved | If the program dies, or the save fails, right after the gateway accepted a message, the row stays `PENDING` and the next dispatch sends it again | The brief says crash recovery is out of scope. A real fix needs an idempotency key (10.3) |
| Guard in memory | Two copies of the program could dispatch the same alert | The brief says one JVM and one shared instance |
| A pending row with no phone or email | Loading fails and that alert's dispatch stops | Treated as broken data; the brief defines only two error codes |
| Everything loaded at once | A huge alert means a huge list in memory | The brief's batches are small and preloaded |
| No fairness between alerts | A big batch queued first is served first | Free workers are shared; quotas were not asked for |
| Limit and offset paging | Deep pages get slower (5.7) | That is what the brief asks for |
| Two fixed accounts | No user database, no lockout, no record of who dispatched | Security is beyond the brief |
| Plain HTTP, password on every request | HTTP Basic is only encoded, not encrypted, and BCrypt runs on each request | HTTPS and tokens belong to deployment, which the brief excludes |
| The request waits for the batch | A dispatch over HTTP answers only when every delivery has finished | The brief asks for synchronous operations and small batches |
| Runner exit status | A refusal prints one line but the program still exits with 0 | The runner is only a demonstration aid |
| Tests need MySQL | They do not start their own database | Docker was not available on the build machine |
| Stand-in starter files | The schema, seed data, gateway classes and expected file were written from the brief | Swap in the real ones and run `./mvnw test` again |

## 12.3 Glossary

| Term | Meaning |
|---|---|
| Atomic | Happens as one indivisible step |
| Authentication | Proving who you are |
| Authorisation | Deciding what you may do |
| BCrypt | A slow, salted way to hash passwords |
| Bean | An object that Spring creates and manages |
| Bounded wait | A wait with a time limit |
| Cache | A store of remembered answers |
| Checked exception | One the compiler forces you to handle or declare |
| Clustered index | The table itself, stored in primary-key order |
| Commit / rollback | Make a transaction's changes permanent / undo them |
| Conditional aggregation | Counting rows that meet a condition with `SUM(condition)` |
| Connection pool | A reusable set of open database connections |
| Controller | A class whose methods answer HTTP requests |
| Covering index | An index that holds every column a query needs |
| `CountDownLatch` | A gate that opens once |
| DAO | Data access object: the class that holds the SQL |
| Decorator | A wrapper with the same interface that adds a feature |
| Dependency injection | Handing an object the things it needs, from outside |
| DTO | Data transfer object: carries data across a boundary |
| Endpoint | One HTTP method and path that the program answers |
| Eviction | Removing a cache entry to make room |
| `ExecutorService` | Java's thread pool |
| Fake | A simple working stand-in used in tests |
| Fail fast | Refuse bad input at the earliest moment |
| Filesort | MySQL sorting rows itself because no index gives the order |
| Flaky test | A test that sometimes fails without a real bug |
| `Future` | A receipt for a result that is not ready yet |
| HTTP Basic | Sign-in by sending the username and password with every request |
| Idempotent | Safe to repeat |
| Immutable | Cannot be changed after creation |
| Interface | A list of methods without code; a promise of what can be done |
| Interrupt | A request to a thread to stop |
| JSON | A text format for data, used for the HTTP answers |
| Keyset pagination | Paging by "rows after the last one seen" |
| N+1 problem | One query for a list, then one more query per item |
| Optimistic locking | Work first, check at the end that nothing changed |
| Pessimistic locking | Lock first, then work |
| Proxy | A stand-in with the same interface that controls access |
| Race condition | A bug that depends on the timing of two threads |
| Record | Java's short form for an immutable data class |
| `Semaphore` | A counter of permits that threads take and give back |
| SQL injection | An attack where input is run as SQL |
| Status code | The three-digit number in an HTTP answer that says how it went |
| Thread | One line of execution in a program |
| Thread confinement | Data used by only one thread, so it needs no protection |
| Thread pool | A fixed, reused team of threads |
| Transaction | A group of changes that all happen or none happen |
| Try-lock | An attempt to lock that gives up at once instead of waiting |
| TTL | Time to live: how long a cache entry is kept |
