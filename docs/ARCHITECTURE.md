# Transaction Ledger — Architecture

## 1. System overview

Two Spring Boot services in one Maven multi-module repository, connected by Kafka.

```mermaid
flowchart LR
    Client([Client / Swagger UI])

    subgraph Ledger["ledger-service :8080"]
        API[REST API]
        Pub[Outbox publisher]
    end

    subgraph Notif["notification-service :8081"]
        Cons[Kafka consumer]
        Disp[Email dispatcher]
    end

    LDB[(MySQL<br/>transactiondb)]
    NDB[(MySQL<br/>notificationdb)]
    K{{Kafka<br/>ledger.transfer-completed.v1}}
    DLT{{Dead-letter topic<br/>...v1.dlt}}
    Mail[Mail server<br/>Mailpit locally]

    Client -->|REST| API
    API -->|accounts, ledger entries, outbox rows| LDB
    Pub -->|reads unpublished rows| LDB
    Pub -->|publish| K
    K --> Cons
    Cons -.->|failed messages| DLT
    Cons -->|notifications| NDB
    Disp -->|reads RECORDED notifications| NDB
    Disp -->|SMTP, retry + circuit breaker| Mail
```

| Module | Responsibility |
|---|---|
| `common-events` | The shared event contract (`TransferCompletedEvent`) and topic names. A plain library with no Spring code. |
| `ledger-service` | Accounts, ledger entries, transfers, idempotency, concurrency control, the outbox and its publisher. |
| `notification-service` | Consumes events, stores notifications, sends emails. Has its own database and no business API. |

Each service owns its data. `notification-service` never reads the ledger's tables, and the services communicate only through events.

## 2. What happens during a transfer

```mermaid
sequenceDiagram
    participant C as Client
    participant L as ledger-service
    participant DB as ledger database
    participant P as Outbox publisher
    participant K as Kafka
    participant N as notification-service
    participant M as Mail server

    C->>L: POST /api/v1/transfer
    L->>DB: BEGIN, lock both accounts (lower id first)
    L->>DB: update balances, insert DEBIT and CREDIT entries
    L->>DB: insert outbox row (the event)
    DB-->>L: COMMIT
    L-->>C: 201 Created (COMPLETED)

    loop every second
        P->>DB: read unpublished outbox rows
        P->>K: send (key = fromAccountId)
        K-->>P: acknowledged
        P->>DB: set published_at
    end

    K->>N: TransferCompleted
    N->>N: store DEBIT and CREDIT notifications (skip duplicates)

    loop every 2 seconds
        N->>M: send email (retry + circuit breaker)
        M-->>N: accepted
        N->>N: mark notification SENT
    end
```

The client gets its response as soon as the transfer is committed. Everything after that is asynchronous.

## 3. What happens when something fails

| Failure | Result |
|---|---|
| A client retries a request after a timeout | Idempotency by `referenceId`: the original result is returned, no money moves twice, no second event is created. |
| Two requests change the same account at the same time | Pessimistic row locks make them run one after the other. No overdraft, no lost update. |
| Kafka is down when a transfer is made | The transfer succeeds. The outbox row stays unpublished and is sent when Kafka is back. |
| `ledger-service` crashes after Kafka confirmed a message but before marking it published | The event is sent again. The consumer ignores the duplicate. |
| A message cannot be parsed | Goes to the dead-letter topic at once. Later messages are unaffected. |
| `notification-service` cannot process a message (for example its database is down) | Retried 3 times, then moved to the dead-letter topic. Replay is manual. |
| The same event is delivered twice | `UNIQUE (event_id, account_id)` prevents a second notification. |
| The mail server is down | Sending is retried, then the circuit breaker opens. Notifications stay `RECORDED` and nothing is lost. After 5 failed rounds a notification becomes `FAILED`. |
| `notification-service` is down | Events wait in Kafka and are processed when it starts again. |

## 4. Design decisions

### Transactional outbox instead of sending to Kafka directly

Writing to the database and to Kafka cannot be made atomic. If the service sent the message first, a failed commit would announce a transfer that never happened. If it committed first, a crash or a Kafka outage would lose the event. Writing the event to an outbox table in the same transaction makes the database the single source of truth, and Kafka delivery a retryable follow-up step. `OutboxService` uses `Propagation.MANDATORY`, so calling it outside a transaction fails immediately instead of silently breaking the guarantee.

### At-least-once delivery with an idempotent consumer

Exactly-once delivery across a database and Kafka is not practical here. At-least-once delivery combined with a consumer that ignores duplicates gives the same visible result, and it is simpler to reason about.

### Pessimistic locking and lock ordering

Balances are the most important data. Locking the account rows (`SELECT ... FOR UPDATE`) before reading the balance makes the rules easy to verify: one writer per account at a time. Transfers always lock the lower account id first, so two opposite transfers between the same accounts cannot deadlock. Database constraints (`CHECK (balance >= 0)`, `CHECK (amount > 0)`, unique `(account_id, reference_id)`) are a second line of defence.

### Idempotency key chosen by the client

The client picks `referenceId` and reuses it when retrying. The server stores it with the ledger entry (unique per account), so no separate idempotency table is needed.

### One database per service

`notification-service` has its own schema (`notificationdb`) and its own Flyway migrations. Locally both schemas live on one MySQL server to save memory. They can be separate servers without any code change, because each service only has its own connection settings.

### Sending email in a separate step

The Kafka listener only stores the notification. A scheduled dispatcher sends the email afterwards. A slow or broken mail server therefore never blocks Kafka consumption, and a failure loses nothing because the notification is already saved. The dispatcher does not hold a database transaction while it waits for the mail server.

### Resilience4j only around the mail call

Retry and circuit breaker belong on calls that leave the system. The email call is the only one. Plain retries would make every notification wait for its own timeout when the server is down. The circuit breaker makes the service fail fast and probe for recovery instead.

### One Dockerfile for all services

A `SERVICE` build argument selects the module to build, so there is one place to maintain the image definition. The build uses a multi-stage Dockerfile: a JDK image compiles the code and a small JRE image runs it as a non-root user.

## 5. Technology choices

| Concern | Choice | Why |
|---|---|---|
| Language and framework | Java 21, Spring Boot 4.1 | Current long-term-support Java and the Spring release line |
| Persistence | MySQL, Spring Data JPA, Flyway | Familiar relational model, schema changes are versioned scripts, `ddl-auto: validate` prevents silent drift |
| Messaging | Apache Kafka (KRaft, single node locally) | Durable log, consumer groups, replay |
| Resilience | Resilience4j | Retry and circuit breaker with metrics |
| Local email | Mailpit | Real SMTP server with a web inbox, free, nothing leaves the machine |
| Tests | JUnit 5, Mockito, AssertJ, Testcontainers | Real MySQL, Kafka and SMTP in Docker for integration tests |
| CI | GitHub Actions | Builds, runs all tests (Docker is available on the runners) and builds both images |

## 6. Known limitations

These are deliberate simplifications for a learning and portfolio project.

- **Single Kafka broker.** No replication. Topics are created automatically with one partition.
- **Polling publisher.** The outbox is polled every second. This adds up to about a second of delay and a small constant database load. Change-data-capture would remove the polling.
- **Outbox clean-up.** Published outbox rows are never deleted.
- **Dead-letter replay is manual.** There is no tool or endpoint to reprocess dead-letter messages.
- **Several `ledger-service` instances.** More than one publisher could send the same row. This is harmless for correctness, because the consumer ignores duplicates, but it wastes work. A row claim (for example `SELECT ... FOR UPDATE SKIP LOCKED`) would avoid it.
- **JSON without a schema registry.** Compatibility is kept by convention (see [EVENTS.md](EVENTS.md)).
- **Placeholder recipients.** The ledger does not store email addresses, so emails go to `account-<id>@example.com`.
- **No authentication or authorization**, and a single implicit currency.
- **Not yet deployed.** An AWS deployment (ECS Fargate, RDS, Terraform) is planned.
