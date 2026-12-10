package com.example.ledger.events;

import jdk.jfr.Enabled;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Published when a money transfer has been committed.
 *
 * This is a contract between services, so treat it carefully:
 *  - Only ADD new optional fields. Never rename or remove one, or old consumers break.
 *  - If a change is not backwards compatible, create a new event and a new topic version instead.
 *
 * @param eventId       unique id of this event. Consumers use it to ignore duplicates, because Kafka
 *                      can deliver the same message more than once.
 * @param schemaVersion version of this structure, so consumers can tell which fields to expect
 * @param occurredAt    when the transfer was committed (UTC)
 * @param fromAccountId the account that was debited
 * @param toAccountId   the account that was credited
 * @param amount        the amount moved (always greater than zero)
 * @param referenceId   the client-supplied reference of the transfer
 * @param description   optional description from the client (may be null)
 */
public record TransferCompletedEvent(
        String eventId,
        int schemaVersion,
        Instant occurredAt,
        Long fromAccountId,
        Long toAccountId,
        BigDecimal amount,
        String referenceId,
        String description) {

    public static final int CURRENT_SCHEMA_VERSION = 1;

    // A record's "compact constructor": runs on every creation (including when JSON is deserialized),
    // so an invalid event can never exist.
    public TransferCompletedEvent {
        requireText(eventId, "eventId");
        Objects.requireNonNull(occurredAt, "occurredAt must not be null");
        Objects.requireNonNull(fromAccountId, "fromAccountId must not be null");
        Objects.requireNonNull(toAccountId, "toAccountId must not be null");
        Objects.requireNonNull(amount, "amount must not be null");
        requireText(referenceId, "referenceId");

        if (schemaVersion < 1) {
            throw new IllegalArgumentException("schemaVersion must be 1 or greater");
        }
        if (fromAccountId.equals(toAccountId)) {
            throw new IllegalArgumentException("fromAccountId and toAccountId must be different");
        }
        if (amount.signum() <= 0) {
            throw new IllegalArgumentException("amount must be greater than zero");
        }
    }

    /** Creates a new event with a fresh unique id, the current schema version and the current time. */
    public static TransferCompletedEvent create(Long fromAccountId,
                                                Long toAccountId,
                                                BigDecimal amount,
                                                String referenceId,
                                                String description) {
        return new TransferCompletedEvent(
                UUID.randomUUID().toString(),
                CURRENT_SCHEMA_VERSION,
                Instant.now(),
                fromAccountId,
                toAccountId,
                amount,
                referenceId,
                description);
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
