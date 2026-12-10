package com.example.notification.service;

import com.example.ledger.events.TransferCompletedEvent;
import com.example.notification.entity.NotificationType;
import com.example.notification.service.NotificationMessageBuilder.BuiltMessage;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationMessageBuilderTest {

    private final NotificationMessageBuilder builder = new NotificationMessageBuilder("Asia/Kolkata");

    // 07:15:30 UTC is 12:45:30 in India (UTC+05:30)
    private TransferCompletedEvent event(String description) {
        return new TransferCompletedEvent(
                "evt-1", 1, Instant.parse("2026-12-10T07:15:30Z"),
                1L, 2L, new BigDecimal("500"), "REF-103", description);
    }

    @Test
    @DisplayName("DEBIT message goes to the sender and shows the receiver account")
    void debitMessage() {
        BuiltMessage message = builder.build(event("Rent"), NotificationType.DEBIT);

        assertThat(message.accountId()).isEqualTo(1L);
        assertThat(message.recipient()).isEqualTo("account-1@example.com");
        assertThat(message.subject()).isEqualTo("Debit alert: 500.00 sent (Ref REF-103)");
        assertThat(message.body())
                .contains("A transfer from your account has been completed.")
                .contains("Amount:       500.00")
                .contains("To account:   2")
                .contains("Reference:    REF-103")
                .contains("Description:  Rent");
    }

    @Test
    @DisplayName("CREDIT message goes to the receiver and shows the sender account")
    void creditMessage() {
        BuiltMessage message = builder.build(event("Rent"), NotificationType.CREDIT);

        assertThat(message.accountId()).isEqualTo(2L);
        assertThat(message.recipient()).isEqualTo("account-2@example.com");
        assertThat(message.subject()).isEqualTo("Credit alert: 500.00 received (Ref REF-103)");
        assertThat(message.body())
                .contains("A transfer to your account has been completed.")
                .contains("From account: 1");
    }

    @Test
    @DisplayName("The date is written in the configured time zone")
    void dateUsesConfiguredZone() {
        BuiltMessage message = builder.build(event("Rent"), NotificationType.DEBIT);

        assertThat(message.body()).contains("10 Dec 2026").contains("12:45");
    }

    @Test
    @DisplayName("A missing description is shown as a dash")
    void missingDescription() {
        BuiltMessage message = builder.build(event(null), NotificationType.DEBIT);

        assertThat(message.body()).contains("Description:  -");
    }

    @Test
    @DisplayName("The message never contains balances")
    void noBalances() {
        BuiltMessage message = builder.build(event("Rent"), NotificationType.CREDIT);

        assertThat(message.body().toLowerCase()).doesNotContain("balance");
    }
}
