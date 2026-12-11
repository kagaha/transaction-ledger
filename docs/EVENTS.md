# Transaction Ledger — Event Contracts

This document describes the messages that `ledger-service` publishes to Kafka and what `notification-service` does with them. The event definition lives in the shared `common-events` module, so both services use the same Java type.

## 1. Overview

| Item | Value |
|---|---|
| Event | `TransferCompleted` |
| Producer | `ledger-service` (through the transactional outbox) |
| Consumer | `notification-service` (consumer group `notification-service`) |
| Topic | `ledger.transfer-completed.v1` |
| Dead-letter topic | `ledger.transfer-completed.v1.dlt` |
| Message key | `fromAccountId` as text, for example `"1"` |
| Message value | JSON text (UTF-8) |
| Delivery guarantee | At least once. Consumers must ignore duplicates. |

One event is produced for each **completed transfer**. Credit and debit transactions, and account creation, do not produce events.

## 2. The `TransferCompleted` event

### Example message

Key: `1`

Value:

```json
{
  "eventId": "3f0c1c52-8a1e-4d0b-9a7e-6c2d9f1b7a10",
  "schemaVersion": 1,
  "occurredAt": "2026-12-10T07:15:30Z",
  "fromAccountId": 1,
  "toAccountId": 2,
  "amount": 500.00,
  "referenceId": "REF-103",
  "description": "Paying rent"
}
```

The value is sent on one line. It is shown formatted here for readability.

### Fields

| Field | Type | Required | Description |
|---|---|---|---|
| `eventId` | String (UUID) | Yes | Unique id of this event. Consumers use it to detect duplicates. |
| `schemaVersion` | Integer | Yes | Version of this structure. Currently `1`. Must be 1 or greater. |
| `occurredAt` | String (ISO-8601 UTC instant) | Yes | When the transfer was committed. |
| `fromAccountId` | Number | Yes | The account that was debited. |
| `toAccountId` | Number | Yes | The account that was credited. Must differ from `fromAccountId`. |
| `amount` | Number (decimal) | Yes | The amount moved. Always greater than zero. |
| `referenceId` | String | Yes | The client-supplied `referenceId` of the transfer. Must not be blank. |
| `description` | String or `null` | No | The description supplied with the transfer. `null` when none was given. |

The rules in the table are enforced when the event is created and again when it is read, so an invalid event cannot be created or processed.

### Choice of key

The key is the debited account, so all events of one sending account go to the same partition and are read in the order they were published.

## 3. Compatibility rules

The event is a contract between services.

1. Only **add** new optional fields. Never rename or remove an existing field.
2. A change that is not backwards compatible gets a new event version and a new topic, for example `ledger.transfer-completed.v2`. The old topic keeps running until every consumer has moved.
3. `schemaVersion` tells a consumer which fields to expect.

Events are plain JSON. There is no schema registry. Avro or Protobuf with a registry would enforce compatibility automatically and is a possible later improvement.

## 4. How events are published (transactional outbox)

Sending a message to Kafka and committing to the database cannot be one atomic operation. Writing to both could lose an event (database committed, Kafka send failed) or announce a transfer that was rolled back. The outbox pattern avoids both problems.

1. The transfer stores the event in the `outbox_events` table **inside the same database transaction** as the transfer. Both are committed together or both roll back.
2. A scheduled publisher in `ledger-service` reads unpublished rows (oldest first, up to 100 per round, every second) and sends each to Kafka. It waits for Kafka to confirm, then sets `published_at`.
3. If Kafka is unavailable, the publisher logs a warning, stops that round and leaves the row unpublished. It stops at the first failure so later events cannot overtake earlier ones. The next round tries again.

A crash between Kafka confirming a message and the database update leads to the same message being sent again. This is why delivery is at least once, and why the consumer ignores duplicates.

### `outbox_events` table (`ledger-service` database)

| Column | Description |
|---|---|
| `id` | Auto-increment id. Defines the publishing order. |
| `event_id` | The event's unique id (unique constraint) |
| `event_type` | `TransferCompleted` |
| `topic` | Topic to publish to |
| `message_key` | Kafka message key |
| `payload` | The event as JSON, sent to Kafka unchanged |
| `created_at` | When the row was written |
| `published_at` | `NULL` until Kafka confirmed the message |

Published rows are currently kept. There is no clean-up job.

## 5. How events are consumed

`notification-service` reads the topic and, for each event:

1. Parses the JSON into a `TransferCompleted` event.
2. Creates **two notifications**: a `DEBIT` for `fromAccountId` and a `CREDIT` for `toAccountId`.
3. Skips a notification that already exists. The pair `(event_id, account_id)` is unique in the database, so a duplicate message cannot create a duplicate notification.

Sending the email is a separate step (section 7), so a slow or failing mail server never blocks the consumer.

### Failure handling

| Problem | What happens |
|---|---|
| The message is not valid JSON, or it breaks the event's rules (for example `amount` is 0) | Not retried. Sent straight to the dead-letter topic. |
| Processing fails (for example the database is unavailable) | Retried 3 more times with growing waits of 1, 2 and 4 seconds. If it still fails, the message is sent to the dead-letter topic. |
| The same event arrives twice | The second copy creates nothing. |

In every case the consumer moves on to the next message, so one bad message cannot block the ones behind it.

### Dead-letter topic

`ledger.transfer-completed.v1.dlt` receives the original message value unchanged. Spring Kafka adds headers whose names start with `kafka_dlt-` that describe the original topic, partition and offset and the exception that caused the failure.

Messages in the dead-letter topic are **not** processed again automatically. After the cause is fixed they have to be inspected and replayed by hand. See [OPERATIONS.md](OPERATIONS.md) for how to look at them.

## 6. `notifications` table (`notification-service` database)

| Column | Description |
|---|---|
| `id` | Auto-increment id |
| `event_id` | The id of the event this notification came from |
| `account_id` | The account the notification is for |
| `type` | `DEBIT` or `CREDIT` |
| `recipient` | Email address |
| `subject`, `body` | The message text |
| `status` | `RECORDED`, `SENT` or `FAILED` (see section 7) |
| `attempts` | Number of failed sending rounds |
| `last_error` | Error from the latest failed round (up to 500 characters) |
| `sent_at` | When the mail server accepted the email |
| `created_at` | When the notification was stored |

`UNIQUE (event_id, account_id)` guarantees at most one notification per account per event.

## 7. Notification delivery

A dispatcher in `notification-service` runs every 2 seconds. It takes up to 50 `RECORDED` notifications, oldest first, and sends each as an email.

| Status | Meaning |
|---|---|
| `RECORDED` | Stored, not sent yet or still being retried |
| `SENT` | The mail server accepted the email |
| `FAILED` | Sending failed in 5 rounds. The dispatcher no longer tries. |

The call to the mail server is protected with Resilience4j:

- **Retry:** up to 3 attempts per round, waiting 0.5 s and then 1 s between them.
- **Circuit breaker:** when at least half of the recent calls (minimum 3, window of 6) fail, the circuit **opens** for 15 seconds. During that time calls fail immediately and the dispatcher pauses without counting an attempt against any notification. Afterwards a few test calls are allowed through, and the circuit closes again if they succeed.
- **Timeouts:** connecting, reading and writing to the mail server time out after 2 to 3 seconds, so a dead server cannot make sending hang.

### Email format

One email is sent to each account.

**Debit notice** (to the sending account)

```
Subject: Debit alert: 500.00 sent (Ref REF-103)

Hello,

A transfer from your account has been completed.

Amount:       500.00
Your account: 1
To account:   2
Reference:    REF-103
Description:  Paying rent
Date/time:    10 Dec 2026, 12:45 PM IST

If you did not expect this transfer, please contact support immediately.

This is an automated message. Please do not reply.
```

**Credit notice** (to the receiving account)

```
Subject: Credit alert: 500.00 received (Ref REF-103)

Hello,

A transfer to your account has been completed.

Amount:       500.00
Your account: 2
From account: 1
Reference:    REF-103
Description:  Paying rent
Date/time:    10 Dec 2026, 12:45 PM IST

If you did not expect this transfer, please contact support immediately.

This is an automated message. Please do not reply.
```

Rules:

- The amount is shown with two decimal places. A missing description is shown as `-`.
- The time is converted to the time zone in `notification.display-zone` (default `Asia/Kolkata`).
- Balances are never included. Only the other account's id is shown, not its owner.
- The ledger does not store email addresses, so the recipient is a **placeholder**: `account-<id>@example.com`. Locally, every email arrives in the Mailpit inbox at `http://localhost:8025`. A real deployment would look up the owner's address.
