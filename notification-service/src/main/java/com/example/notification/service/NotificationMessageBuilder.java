package com.example.notification.service;

import com.example.ledger.events.TransferCompletedEvent;
import com.example.notification.entity.NotificationType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.RoundingMode;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * Turns an event into the text a user would read. It has no database and no Kafka code,
 * so it is easy to test.
 */
@Component
public class NotificationMessageBuilder {

    /** The finished message for one recipient. */
    public record BuiltMessage(Long accountId, String recipient, String subject, String body) {
    }

    private final DateTimeFormatter dateFormat;

    public NotificationMessageBuilder(@Value("${notification.display-zone:Asia/Kolkata}") String zone) {
        this.dateFormat = DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a z", Locale.ENGLISH)
                .withZone(ZoneId.of(zone));
    }

    public BuiltMessage build(TransferCompletedEvent event, NotificationType type) {
        String amount = event.amount().setScale(2, RoundingMode.HALF_UP).toPlainString();
        String description = (event.description() == null || event.description().isBlank())
                ? "-" : event.description();
        String when = dateFormat.format(event.occurredAt());

        Long accountId;
        String subject;
        String intro;
        String otherParty;

        if (type == NotificationType.DEBIT) {
            accountId = event.fromAccountId();
            subject = "Debit alert: " + amount + " sent (Ref " + event.referenceId() + ")";
            intro = "A transfer from your account has been completed.";
            otherParty = "To account:   " + event.toAccountId();
        } else {
            accountId = event.toAccountId();
            subject = "Credit alert: " + amount + " received (Ref " + event.referenceId() + ")";
            intro = "A transfer to your account has been completed.";
            otherParty = "From account: " + event.fromAccountId();
        }

        String body = """
                Hello,

                %s

                Amount:       %s
                Your account: %d
                %s
                Reference:    %s
                Description:  %s
                Date/time:    %s

                If you did not expect this transfer, please contact support immediately.

                This is an automated message. Please do not reply.
                """.formatted(intro, amount, accountId, otherParty, event.referenceId(), description, when);

        return new BuiltMessage(accountId, recipientFor(accountId), subject, body);
    }

    // The ledger does not store emails yet, so the demo uses a placeholder address.
    private String recipientFor(Long accountId) {
        return "account-" + accountId + "@example.com";
    }
}
