package com.example.ledger.events;

/**
 * Names of the Kafka topics, defined once so the producer and the consumer can never disagree.
 * The version suffix (.v1) belongs to the event's structure: a breaking change gets a new topic (.v2).
 */
public final class EventTopics {

    public static final String TRANSFER_COMPLETED = "ledger.transfer-completed.v1";

    /** Where the consumer sends messages it could not process (the "dead-letter" topic). */
    public static final String TRANSFER_COMPLETED_DLT = TRANSFER_COMPLETED + ".dlt";

    private EventTopics() {
        // constants only, never instantiated
    }
}
