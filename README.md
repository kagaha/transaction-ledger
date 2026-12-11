# Transaction Ledger

[![CI](https://github.com/kagaha/transaction-ledger/actions/workflows/ci.yml/badge.svg)](https://github.com/kagaha/transaction-ledger/actions/workflows/ci.yml)

An event-driven money-transfer backend built with Spring Boot. A **ledger service** keeps accounts and transactions consistent under concurrent use and retries. A separate **notification service** reacts to completed transfers through Kafka and sends emails.

## Highlights

- **Safe with money:** pessimistic row locks, ordered locking to avoid deadlocks, and database constraints, verified by multi-threaded tests against a real MySQL.
- **Safe to retry:** idempotent by client-supplied `referenceId`. A retry returns the original result, and a conflicting reuse returns `409`.
- **Reliable events:** the transactional outbox pattern, so a transfer and its event are committed together, and no event is lost if Kafka is down.
- **Resilient consumer:** duplicate-safe processing, retries with backoff, and a dead-letter topic.
- **Protected remote call:** Resilience4j retry and circuit breaker around email sending.
- **One command to run:** Docker Compose starts both services, MySQL, Kafka, a Kafka web UI and a fake mail server.
- **Tested at every level:** unit, web-layer, and integration tests with real MySQL, Kafka and SMTP in Docker (Testcontainers), run by GitHub Actions on every push.

## Architecture

```mermaid
flowchart LR
    Client([Client / Swagger UI]) -->|REST| L[ledger-service :8080]
    L --> LDB[(MySQL<br/>transactiondb)]
    L -->|outbox publisher| K{{Kafka<br/>ledger.transfer-completed.v1}}
    K --> N[notification-service :8081]
    K -.->|failed messages| DLT{{Dead-letter topic}}
    N --> NDB[(MySQL<br/>notificationdb)]
    N -->|SMTP, retry + circuit breaker| M[Mail server<br/>Mailpit locally]
```

1. A client calls `POST /api/v1/transfer`.
2. `ledger-service` moves the money and, **in the same database transaction**, stores a `TransferCompleted` event in an outbox table. It then returns `201 Created`.
3. A background publisher sends the outbox rows to Kafka.
4. `notification-service` consumes the event, stores a debit and a credit notification (ignoring duplicates), and emails both accounts.

More detail, sequence diagram, failure behaviour and design decisions: [Architecture](docs/ARCHITECTURE.md).

## Technology

| Area | Technology |
|---|---|
| Language, framework | Java 21, Spring Boot 4.1.2, Maven (multi-module) |
| Persistence | MySQL 8.4, Spring Data JPA / Hibernate, Flyway |
| Messaging | Apache Kafka (KRaft mode), Spring for Apache Kafka |
| Resilience | Resilience4j (retry, circuit breaker) |
| API docs | Springdoc OpenAPI (Swagger UI) |
| Monitoring | Spring Boot Actuator (health, circuit breaker state) |
| Testing | JUnit 5, Mockito, AssertJ, Spring MockMvc, Testcontainers (MySQL, Kafka, Mailpit), Awaitility |
| Packaging, CI | Docker (multi-stage build), Docker Compose, GitHub Actions |
| Local tools | Kafka UI, Mailpit (fake SMTP server with a web inbox) |

## Quick start (Docker Compose)

### Prerequisites

- Docker Desktop (or Docker Engine with the Compose plugin)
- Git

Java and Maven are **not** needed to run the system this way. The images are built inside Docker.

### Steps

```bash
git clone https://github.com/kagaha/transaction-ledger.git
cd transaction-ledger

cp .env.example .env          # Windows: copy .env.example .env
# open .env and replace the placeholder DB_PASSWORD with a password of your choice

docker compose up --build
```

The first build takes a few minutes. Wait until both services report healthy (`docker compose ps`).

| What | Address |
|---|---|
| Ledger API and Swagger UI | http://localhost:8080/swagger-ui.html |
| Mailpit (all emails arrive here) | http://localhost:8025 |
| Kafka UI (topics and messages) | http://localhost:8085 |
| Notification service health | http://localhost:8081/actuator/health |
| MySQL (for a database tool) | `localhost:3307`, user `ledger`, password from `.env` |

Stop with `Ctrl+C`, then `docker compose down`. Add `-v` to delete the stored databases as well.

### Try it

The easiest way is Swagger UI. With `curl` (Linux, macOS, Git Bash), on a fresh database:

```bash
# two accounts (they get ids 1 and 2)
curl -s -X POST localhost:8080/api/v1/accounts -H "Content-Type: application/json" -d '{"name":"Alice"}'
curl -s -X POST localhost:8080/api/v1/accounts -H "Content-Type: application/json" -d '{"name":"Bob"}'

# put money into Alice's account
curl -s -X POST localhost:8080/api/v1/accounts/1/transactions -H "Content-Type: application/json" \
  -d '{"type":"CREDIT","amount":1000,"referenceId":"DEP-1"}'

# transfer 250 from Alice to Bob
curl -s -X POST localhost:8080/api/v1/transfer -H "Content-Type: application/json" \
  -d '{"fromAccountId":1,"toAccountId":2,"amount":250,"referenceId":"TRF-1","description":"Rent"}'
```

Then:

1. Open **Mailpit** (http://localhost:8025): two emails, a debit alert and a credit alert.
2. Open **Kafka UI** (http://localhost:8085) → Topics → `ledger.transfer-completed.v1` → Messages: the event.
3. Send the transfer **again with the same `referenceId`**: you get the same response, the balances do not change, and no new email or event appears.

More experiments, such as stopping Kafka or the mail server, are in [Operations](docs/OPERATIONS.md).

## Running the services from your IDE

Use this when you want to debug the code. Docker runs only the infrastructure.

```bash
docker compose up -d mysql kafka mailpit
./mvnw -DskipTests install        # once: builds common-events into your local Maven repository
```

Then run `TransactionLedgerApplication` (ledger-service) and `NotificationServiceApplication` (notification-service) from the IDE, or:

```bash
./mvnw -pl ledger-service spring-boot:run
./mvnw -pl notification-service spring-boot:run
```

Set these environment variables for both (PowerShell: `$env:NAME = "value"`):

```
DB_USERNAME=ledger
DB_PASSWORD=<the password from your .env>
```

and for `ledger-service` also `SPRING_DATASOURCE_URL=jdbc:mysql://localhost:3307/transactiondb`.

The first run of Compose creates both databases. `notification-service` already defaults to `localhost:3307`, `localhost:9092` (Kafka) and `localhost:1025` (mail).

## Configuration

Credentials are never stored in the repository. Everything is configured with environment variables, and any Spring property can also be overridden by its environment-variable form.

| Variable | Service | Default | Description |
|---|---|---|---|
| `DB_PASSWORD` | both | none (required) | Database password |
| `DB_USERNAME` | both | `root` (ledger), `ledger` (notification) | Database user |
| `SPRING_DATASOURCE_URL` | both | local MySQL URL in `application.yaml` | JDBC URL |
| `KAFKA_BOOTSTRAP_SERVERS` | both | `localhost:9092` | Kafka address |
| `OUTBOX_PUBLISHER_ENABLED` | ledger | `true` | Turns the outbox publisher on or off |
| `MAIL_HOST` | notification | `localhost` | SMTP server |
| `MAIL_PORT` | notification | `1025` | SMTP port |

In Docker Compose, `DB_PASSWORD` comes from your `.env` file, which is ignored by Git. Never commit real passwords.

## API

`ledger-service` exposes six endpoints:

| # | Method | Endpoint | Description |
|---|---|---|---|
| 1 | POST | `/api/v1/accounts` | Create an account |
| 2 | GET | `/api/v1/accounts/{id}` | Get account details |
| 3 | GET | `/api/v1/accounts/{id}/balance` | Get the current balance |
| 4 | POST | `/api/v1/accounts/{id}/transactions` | Create a credit or debit transaction |
| 5 | GET | `/api/v1/accounts/{id}/transactions` | Paginated transaction history, optional type filter |
| 6 | POST | `/api/v1/transfer` | Transfer money between two accounts |

Requests, responses, validation rules and error formats: [API Contracts](docs/API_CONTRACTS.md). Interactive documentation: http://localhost:8080/swagger-ui.html.

### Idempotent requests

Credit/debit transactions and transfers can be retried safely by sending the **same `referenceId`**.

| Situation | Result |
|---|---|
| New `referenceId` | Processed normally |
| Same `referenceId`, identical request | Original result returned (`201`), nothing changes again |
| Same `referenceId`, different request | `409 Conflict` |
| An earlier attempt with this `referenceId` failed | Nothing was saved, so the retry is processed normally |

### Errors

All errors use one structure: `timestamp`, `status`, `error`, `message`.

| Situation | Status |
|---|---|
| Invalid input, malformed JSON, unknown fields, same source and destination account | `400` |
| Account not found | `404` |
| `referenceId` already used by a different request | `409` |
| Insufficient funds | `422` |

## Events and notifications

Every completed transfer publishes a `TransferCompleted` event to the Kafka topic `ledger.transfer-completed.v1`. `notification-service` turns it into one email per account.

| | |
|---|---|
| Key | the sending account id |
| Value | JSON: `eventId`, `schemaVersion`, `occurredAt`, `fromAccountId`, `toAccountId`, `amount`, `referenceId`, `description` |
| Delivery | at least once, duplicates ignored by the consumer |
| Failed messages | retried 3 times, then moved to `ledger.transfer-completed.v1.dlt` |

Full contract, email templates and failure handling: [Events](docs/EVENTS.md).

## How reliability is achieved

| Concern | Mechanism |
|---|---|
| Two requests change one account at once | Pessimistic write lock (`SELECT ... FOR UPDATE`) before the balance is read |
| Opposite transfers between the same two accounts | Accounts are always locked lowest id first, so no deadlock |
| Overdraft or lost update, even if the code had a bug | Database constraints: `CHECK (balance >= 0)`, `CHECK (amount > 0)`, unique `(account_id, reference_id)` |
| Client retries after a timeout | Idempotency by `referenceId` |
| Transfer committed but the event lost, or an event for a transfer that rolled back | Transactional outbox: both in one database transaction |
| Kafka is down | The transfer still succeeds. The event is published when Kafka returns. |
| The same event is delivered twice | `UNIQUE (event_id, account_id)` on notifications |
| A bad message in the topic | Dead-letter topic. Other messages continue. |
| The mail server is down | Retry, then circuit breaker. Notifications stay stored and are sent later. |
| Schema changes drifting from the code | Flyway migrations and Hibernate `ddl-auto: validate` |

## Testing

Docker must be running, because integration tests start MySQL, Kafka and a mail server in temporary containers.

```bash
./mvnw -B verify
```

| Layer | What it covers | Infrastructure |
|---|---|---|
| Unit tests | Business rules (balances, validation, lock order, idempotency), outbox publisher behaviour when Kafka fails, notification creation and duplicate handling, email dispatcher behaviour | None (Mockito) |
| Web-layer tests | Validation, JSON, status codes and error responses of every endpoint | None (`@WebMvcTest`) |
| Integration tests | Whole services against real MySQL with Flyway migrations, including actuator health | MySQL |
| Concurrency tests | Many threads at once: no deadlocks, no overdrafts, no lost updates, consistent ledger afterwards | MySQL |
| Idempotency tests | Replays return the original result, conflicts are rejected | MySQL |
| Outbox tests | Exactly one event per transfer, none for failures or replays, rollback together with the transfer | MySQL |
| Kafka tests | A transfer reaches Kafka exactly once, in order. The consumer stores notifications, ignores duplicates and dead-letters bad messages. | MySQL, Kafka |
| Email tests | Real emails arrive in Mailpit. With the mail server down, notifications are kept and the circuit opens. | MySQL, Kafka, Mailpit |

Run one test class:

```bash
./mvnw -B test -Dtest=ConcurrencyIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false
```

GitHub Actions runs `./mvnw -B verify` and then builds the Docker image of each service on every push and pull request.

## Project structure

```
transaction-ledger/
├── pom.xml                  parent POM (modules below)
├── common-events/           shared event contract and topic names (no Spring code)
├── ledger-service/          REST API, ledger, idempotency, outbox, Kafka publisher (port 8080)
├── notification-service/    Kafka consumer, notifications, email sending (port 8081)
├── docker/mysql-init/       creates the second database on the first start of MySQL
├── Dockerfile               one multi-stage Dockerfile; the SERVICE build argument picks the module
├── docker-compose.yml       the whole system
├── .env.example             template for your local .env
├── .github/workflows/       CI pipeline
└── docs/                    detailed documentation
```

## Documentation

| Document | Contents |
|---|---|
| [Architecture](docs/ARCHITECTURE.md) | Diagrams, failure scenarios, design decisions, known limitations |
| [API Contracts](docs/API_CONTRACTS.md) | Every endpoint: requests, responses, errors, health endpoints |
| [Events](docs/EVENTS.md) | Kafka event contract, outbox, consumer behaviour, email format |
| [Assumptions](docs/ASSUMPTIONS.md) | Business rules and implementation assumptions |
| [Operations](docs/OPERATIONS.md) | Ports, useful queries and commands, experiments, troubleshooting |

## Limitations and next steps

- No authentication or authorization, and a single implicit currency.
- Emails go to placeholder addresses (`account-<id>@example.com`), because the ledger stores no email addresses. Locally they land in Mailpit.
- One Kafka broker, JSON events without a schema registry, and manual replay of dead-letter messages.
- Planned: a short-lived AWS deployment (ECS Fargate, RDS, Terraform) with a GitHub Actions deploy workflow.

See [Architecture](docs/ARCHITECTURE.md#6-known-limitations) for the full list.
