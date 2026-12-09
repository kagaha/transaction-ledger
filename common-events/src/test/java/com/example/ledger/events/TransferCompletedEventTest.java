package com.example.ledger.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** Plain unit tests: no Spring, no database. */
class TransferCompletedEventTest {

    private static TransferCompletedEvent valid() {
        return TransferCompletedEvent.create(1L, 2L, new BigDecimal("50.00"), "REF-1", "rent");
    }

    @Test
    void create_fillsInIdVersionAndTime() {
        Instant before = Instant.now();

        TransferCompletedEvent event = valid();

        assertThat(event.eventId()).isNotBlank();
        assertThat(event.schemaVersion()).isEqualTo(TransferCompletedEvent.CURRENT_SCHEMA_VERSION);
        assertThat(event.occurredAt()).isBetween(before, Instant.now());
        assertThat(event.fromAccountId()).isEqualTo(1L);
        assertThat(event.toAccountId()).isEqualTo(2L);
        assertThat(event.amount()).isEqualByComparingTo("50.00");
        assertThat(event.referenceId()).isEqualTo("REF-1");
        assertThat(event.description()).isEqualTo("rent");
    }

    @Test
    void create_givesEveryEventADifferentId() {
        assertThat(valid().eventId()).isNotEqualTo(valid().eventId());
    }

    @Test
    void descriptionIsOptional() {
        TransferCompletedEvent event =
                TransferCompletedEvent.create(1L, 2L, new BigDecimal("1.00"), "REF-1", null);

        assertThat(event.description()).isNull();
    }

    @Test
    void sameAccountOnBothSides_isRejected() {
        assertThatThrownBy(() -> TransferCompletedEvent.create(1L, 1L, new BigDecimal("1.00"), "REF-1", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must be different");
    }

    @Test
    void zeroAmount_isRejected() {
        assertThatThrownBy(() -> TransferCompletedEvent.create(1L, 2L, BigDecimal.ZERO, "REF-1", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("greater than zero");
    }

    @Test
    void negativeAmount_isRejected() {
        assertThatThrownBy(() -> TransferCompletedEvent.create(1L, 2L, new BigDecimal("-5.00"), "REF-1", null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void blankReferenceId_isRejected() {
        assertThatThrownBy(() -> TransferCompletedEvent.create(1L, 2L, new BigDecimal("1.00"), "  ", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("referenceId");
    }

    @Test
    void missingAccount_isRejected() {
        assertThatThrownBy(() -> TransferCompletedEvent.create(null, 2L, new BigDecimal("1.00"), "REF-1", null))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> TransferCompletedEvent.create(1L, null, new BigDecimal("1.00"), "REF-1", null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void invalidSchemaVersion_isRejected() {
        assertThatThrownBy(() -> new TransferCompletedEvent(
                "id-1", 0, Instant.now(), 1L, 2L, new BigDecimal("1.00"), "REF-1", null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("schemaVersion");
    }

    @Test
    void topicNames_areStable() {
        // These names are part of the contract between services: changing one is a breaking change.
        assertThat(EventTopics.TRANSFER_COMPLETED).isEqualTo("ledger.transfer-completed.v1");
        assertThat(EventTopics.TRANSFER_COMPLETED_DLT).isEqualTo("ledger.transfer-completed.v1.dlt");
    }
}
