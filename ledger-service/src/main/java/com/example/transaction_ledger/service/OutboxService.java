package com.example.transaction_ledger.service;

import com.example.ledger.events.EventTopics;
import com.example.ledger.events.TransferCompletedEvent;
import com.example.transaction_ledger.entity.OutboxEvent;
import com.example.transaction_ledger.repository.OutboxEventRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes events into the outbox table.
 *
 * Propagation.MANDATORY means: this method refuses to run unless a database transaction is already
 * open. That is the whole point of the pattern. The event must be saved in the SAME transaction as
 * the business change, so they are committed together or rolled back together. If someone calls this
 * method outside a transaction by mistake, it fails immediately instead of silently breaking the guarantee.
 */
@Service
public class OutboxService {

    public static final String EVENT_TYPE_TRANSFER_COMPLETED = "TransferCompleted";

    private final OutboxEventRepository outboxEventRepository;
    private final JsonMapper jsonMapper;

    public OutboxService(OutboxEventRepository outboxEventRepository, JsonMapper jsonMapper) {
        this.outboxEventRepository = outboxEventRepository;
        this.jsonMapper = jsonMapper;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public OutboxEvent recordTransferCompleted(TransferCompletedEvent event) {
        // Jackson 3 (Spring Boot 4) throws unchecked exceptions, which also roll the transaction back.
        String payload = jsonMapper.writeValueAsString(event);

        OutboxEvent row = new OutboxEvent(
                event.eventId(),
                EVENT_TYPE_TRANSFER_COMPLETED,
                EventTopics.TRANSFER_COMPLETED,
                // Key = the debited account, so all events of one account stay in order within Kafka.
                String.valueOf(event.fromAccountId()),
                payload);

        return outboxEventRepository.save(row);
    }
}
