# Transaction Ledger — Running and Troubleshooting

How to run the whole system, look inside it, and fix the problems you are most likely to meet.

## 1. Ports and URLs

When started with `docker compose up`:

| What | Address | Notes |
|---|---|---|
| `ledger-service` API | http://localhost:8080 | |
| Swagger UI | http://localhost:8080/swagger-ui.html | Try the API in the browser |
| `notification-service` | http://localhost:8081 | Health and resilience endpoints only |
| Mailpit inbox | http://localhost:8025 | Every notification email lands here |
| Kafka UI | http://localhost:8085 | Topics, messages, consumer groups |
| Kafka (from your computer) | `localhost:9092` | A browser cannot open this; it is not a web address |
| Kafka (from inside Docker) | `kafka:19092` | Used by the services |
| MySQL | `localhost:3307` | Databases `transactiondb` (ledger) and `notificationdb` (notifications). User `ledger`, password from your `.env`. |
| Mailpit SMTP | `localhost:1025` | |

MySQL is on 3307 so it does not clash with a MySQL installed on your computer (3306).

## 2. Everyday commands

```bash
docker compose up --build        # build and start everything
docker compose up -d             # start in the background
docker compose logs -f app       # follow ledger-service logs
docker compose logs -f notification-service
docker compose ps                # what is running and healthy
docker compose stop kafka        # stop one service
docker compose start kafka
docker compose down              # stop and remove containers (data is kept)
docker compose down -v           # also delete the databases (a clean start)
```

`docker compose down -v` is needed once if you change the files in `docker/mysql-init`, because MySQL only runs those scripts when its data folder is empty.

## 3. Looking inside

### Ledger database (`transactiondb`)

```sql
-- Latest ledger entries
SELECT * FROM transactions ORDER BY id DESC LIMIT 10;

-- Events waiting to be sent to Kafka (should normally be empty or very short)
SELECT id, event_id, created_at FROM outbox_events WHERE published_at IS NULL ORDER BY id;

-- Latest events and when they were sent
SELECT id, event_id, message_key, created_at, published_at
FROM outbox_events ORDER BY id DESC LIMIT 10;

-- Which migrations have run
SELECT version, description, success FROM flyway_schema_history;
```

### Notification database (`notificationdb`)

```sql
-- How many notifications are in each state
SELECT status, COUNT(*) FROM notifications GROUP BY status;

-- Notifications that could not be sent
SELECT id, recipient, attempts, last_error FROM notifications WHERE status <> 'SENT';

-- Latest notifications
SELECT id, event_id, account_id, type, recipient, subject, status, sent_at
FROM notifications ORDER BY id DESC LIMIT 10;
```

### Kafka

In Kafka UI open **Topics → ledger.transfer-completed.v1 → Messages**. Or from the command line:

```bash
# list topics
docker compose exec kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:19092 --list

# read every message of the topic, with its key
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:19092 --topic ledger.transfer-completed.v1 \
  --from-beginning --property print.key=true

# read the dead-letter topic, including the headers that explain the failure
docker compose exec kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:19092 --topic ledger.transfer-completed.v1.dlt \
  --from-beginning --property print.headers=true
```

On Windows PowerShell, write each command on one line (remove the `\` line breaks).

### Resilience state

```
http://localhost:8081/actuator/circuitbreakers
http://localhost:8081/actuator/retries
```

## 4. Experiments that show the safety nets working

| Experiment | What to do | What you should see |
|---|---|---|
| **Kafka outage** | `docker compose stop kafka`, make a transfer, check `outbox_events`, then `docker compose start kafka` | The transfer succeeds. The row has `published_at = NULL` until Kafka is back, then it is filled in and the notifications appear. |
| **Mail outage** | `docker compose stop mailpit`, make a transfer, open `/actuator/circuitbreakers`, then `docker compose start mailpit` | Notifications stay `RECORDED`. The `email` circuit goes `OPEN`. About 15 seconds after Mailpit is back the emails arrive and the circuit closes. |
| **Retry safety** | Send the same transfer twice with the same `referenceId` | Both return `201`. Balances change once, there is one outbox row, one pair of emails. |
| **Conflicting retry** | Send the same `referenceId` with a different amount | `409 Conflict` |
| **Poison message** | In Kafka UI use *Produce Message* on `ledger.transfer-completed.v1` with the value `this is not json` | The message appears on the `.dlt` topic. Normal transfers keep working. |

## 5. Running the tests

```bash
./mvnw -B verify
```

- **Docker must be running.** Integration tests start MySQL, Kafka and Mailpit in temporary containers and remove them afterwards. The first run downloads the images and is slow.
- Integration tests do not use your local MySQL or your `.env`.
- Run one test class: `./mvnw -B test -Dtest=OutboxKafkaIntegrationTest -Dsurefire.failIfNoSpecifiedTests=false`
- The Kafka test containers use `apache/kafka:3.9.1`. Version 3.9.0 fails to start under Testcontainers (Kafka issue KAFKA-18281).

## 6. Troubleshooting

| Symptom | Likely cause and fix |
|---|---|
| `docker compose up` stops with `Set DB_PASSWORD in a .env file` | Copy `.env.example` to `.env` and set `DB_PASSWORD`. |
| Integration tests fail immediately with `ExceptionInInitializerError` or a Docker connection error | Docker Desktop is not running. Start it and run again. |
| Tests fail with `Schema validation: missing column` | A Flyway migration did not run. Check that the file is in `src/main/resources/db/migration`, is named `V<number>__description.sql` (two underscores) and **ends with `.sql`**. Windows Explorer can hide a missing extension. |
| Transfer returns `COMPLETED` but there is no new `outbox_events` row | The request was probably a replay of an earlier `referenceId`. Use a new one. Also check that you are looking at port **3307**, database `transactiondb`, and refresh your database tool. |
| Browser shows an error at `localhost:9092` | Expected. Kafka is not a web server. Use Kafka UI (port 8085). |
| `notification-service` fails at start with `Unknown database 'notificationdb'` | The MySQL volume was created before `docker/mysql-init/01-notificationdb.sql` existed. Run `docker compose down -v`, then `docker compose up --build`. |
| `outbox_events` rows stay unpublished | Kafka is unreachable, or the publisher is disabled (`OUTBOX_PUBLISHER_ENABLED=false`). Look for `Could not publish outbox event` in the ledger logs. |
| Notifications stay `RECORDED` | The mail server is unreachable or the circuit is open. Check `/actuator/circuitbreakers` and that Mailpit is running. |
| The ledger log fills with `select ... from outbox_events` | That is the publisher polling every second with SQL logging on. Compose sets `SPRING_JPA_SHOW_SQL=false` to hide it. |
| Docker build error `Child module ... does not exist` | The `Dockerfile` does not copy every module listed in the parent `pom.xml`. Use the repository's current `Dockerfile`. |
| A change does not show up in the running container | The image is stale. Run `docker compose build --no-cache app notification-service`, then `docker compose up`. |
| Port already in use | Another program uses 8080, 8081, 8085, 8025, 9092 or 3307. Stop it, or change the left side of the port mapping in `docker-compose.yml`. |
| Maven fails to download the wrapper distribution in CI | Pin a released Maven version in `.mvn/wrapper/maven-wrapper.properties`. |

## 7. Security notes

- Never commit `.env` or real passwords. `.env` is listed in `.gitignore`; `.env.example` contains only a placeholder.
- Passwords are passed to containers as environment variables at runtime and are not stored in any image.
- There is no authentication on the API. It is intended for local development and demonstration.
