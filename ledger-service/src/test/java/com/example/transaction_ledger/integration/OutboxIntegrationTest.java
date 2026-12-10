package com.example.transaction_ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.ledger.events.EventTopics;
import com.example.ledger.events.TransferCompletedEvent;
import com.example.transaction_ledger.dto.request.TransferRequest;
import com.example.transaction_ledger.entity.Account;
import com.example.transaction_ledger.entity.OutboxEvent;
import com.example.transaction_ledger.exception.DuplicateReferenceException;
import com.example.transaction_ledger.exception.InsufficientFundsException;
import com.example.transaction_ledger.service.OutboxService;
import com.example.transaction_ledger.service.TransferService;
import com.example.transaction_ledger.support.AbstractIntegrationTest;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.IllegalTransactionStateException;
import tools.jackson.databind.json.JsonMapper;

/**
 * INTEGRATION TEST: the transactional outbox (real MySQL, no Kafka needed yet).
 *
 * Rule being tested: a transfer writes exactly one TransferCompleted event into the outbox table,
 * in the same transaction as the money movement. No transfer, no event. One transfer, one event.
 */
class OutboxIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    TransferService transferService;

    @Autowired
    OutboxService outboxService;

    @Autowired
    JsonMapper jsonMapper;

    // ------------------------------------------------------------ happy path

    @Test
    void successfulTransfer_recordsExactlyOneEvent_withTheRightContent() {
        long a = createAccount("A", "500.00");
        long b = createAccount("B", "0.00");

        transferService.transferAmount(request(a, b, "50.00", "OUT-1", "rent"));

        List<OutboxEvent> rows = outboxEventRepository.findAll();
        assertThat(rows).hasSize(1);

        OutboxEvent row = rows.get(0);
        assertThat(row.getTopic()).isEqualTo(EventTopics.TRANSFER_COMPLETED);
        assertThat(row.getEventType()).isEqualTo("TransferCompleted");
        assertThat(row.getMessageKey()).isEqualTo(String.valueOf(a));
        assertThat(row.getPublishedAt()).isNull();          // not sent yet
        assertThat(row.getCreatedAt()).isNotNull();

        // The stored JSON must turn back into the same event
        TransferCompletedEvent event = jsonMapper.readValue(row.getPayload(), TransferCompletedEvent.class);
        assertThat(event.eventId()).isEqualTo(row.getEventId());
        assertThat(event.schemaVersion()).isEqualTo(TransferCompletedEvent.CURRENT_SCHEMA_VERSION);
        assertThat(event.fromAccountId()).isEqualTo(a);
        assertThat(event.toAccountId()).isEqualTo(b);
        assertThat(event.amount()).isEqualByComparingTo("50.00");
        assertThat(event.referenceId()).isEqualTo("OUT-1");
        assertThat(event.description()).isEqualTo("rent");
        assertThat(event.occurredAt()).isNotNull();
    }

    @Test
    void twoDifferentTransfers_recordTwoEvents_withDifferentIds() {
        long a = createAccount("A", "500.00");
        long b = createAccount("B", "0.00");

        transferService.transferAmount(request(a, b, "10.00", "OUT-2", null));
        transferService.transferAmount(request(a, b, "20.00", "OUT-3", null));

        List<OutboxEvent> rows = outboxEventRepository.findAll();
        assertThat(rows).hasSize(2);
        assertThat(rows).extracting(OutboxEvent::getEventId).doesNotHaveDuplicates();
    }

    // -------------------------------------------------- no transfer, no event

    @Test
    void failedTransfer_recordsNoEvent() {
        long a = createAccount("A", "10.00");
        long b = createAccount("B", "0.00");

        assertThatThrownBy(() -> transferService.transferAmount(request(a, b, "50.00", "OUT-4", null)))
                .isInstanceOf(InsufficientFundsException.class);

        assertThat(outboxEventRepository.count()).isZero();
    }


    @Test
    void retryOfAnAlreadyCompletedTransfer_doesNotRecordASecondEvent() {
        long a = createAccount("A", "500.00");
        long b = createAccount("B", "0.00");
        TransferRequest request = request(a, b, "50.00", "OUT-5", "rent");

        transferService.transferAmount(request);
        transferService.transferAmount(request);   // client retries: replayed, nothing new happens

        assertThat(outboxEventRepository.count()).isEqualTo(1);
    }

    @Test
    void conflictingRequestWithTheSameReference_recordsNoEvent() {
        long a = createAccount("A", "500.00");
        long b = createAccount("B", "0.00");
        transferService.transferAmount(request(a, b, "50.00", "OUT-6", "rent"));

        assertThatThrownBy(() -> transferService.transferAmount(request(a, b, "75.00", "OUT-6", "rent")))
                .isInstanceOf(DuplicateReferenceException.class);

        assertThat(outboxEventRepository.count()).isEqualTo(1);   // only the first transfer's event
    }

    @Test
    void tenParallelTransfers_recordTenEvents() throws Exception {
        long a = createAccount("A", "1000.00");
        long b = createAccount("B", "0.00");

        ExecutorService pool = Executors.newFixedThreadPool(10);
        try {
            CountDownLatch ready = new CountDownLatch(10);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Object>> futures = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                final String ref = "PAR-" + i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return transferService.transferAmount(request(a, b, "10.00", ref, null));
                }));
            }
            ready.await();
            go.countDown();
            for (Future<Object> future : futures) {
                future.get(60, TimeUnit.SECONDS);   // rethrows if a task failed
            }
        } finally {
            pool.shutdownNow();
        }

        List<OutboxEvent> rows = outboxEventRepository.findAll();
        assertThat(rows).hasSize(10);
        assertThat(rows).extracting(OutboxEvent::getEventId).doesNotHaveDuplicates();
    }

    // ------------------------------------------------------------- the guard

    @Test
    void outboxService_refusesToRunWithoutAnOpenTransaction() {
        TransferCompletedEvent event =
                TransferCompletedEvent.create(1L, 2L, new BigDecimal("1.00"), "OUT-7", null);

        // Called directly, outside any transaction: must fail instead of silently breaking the guarantee
        assertThatThrownBy(() -> outboxService.recordTransferCompleted(event))
                .isInstanceOf(IllegalTransactionStateException.class);

        assertThat(outboxEventRepository.count()).isZero();
    }

    // ------------------------------------------------- the publisher's query

    @Test
    void unpublishedQuery_returnsOnlyUnsentEvents_oldestFirst() {
        long a = createAccount("A", "500.00");
        long b = createAccount("B", "0.00");
        transferService.transferAmount(request(a, b, "10.00", "Q-1", null));
        transferService.transferAmount(request(a, b, "10.00", "Q-2", null));
        transferService.transferAmount(request(a, b, "10.00", "Q-3", null));

        // Pretend the oldest one has already been sent
        List<OutboxEvent> all = outboxEventRepository.findAll();
        OutboxEvent oldest = all.stream().min((x, y) -> Long.compare(x.getId(), y.getId())).orElseThrow();
        oldest.markPublished(LocalDateTime.now());
        outboxEventRepository.save(oldest);

        List<OutboxEvent> pending = outboxEventRepository.findTop100ByPublishedAtIsNullOrderByIdAsc();

        assertThat(pending).hasSize(2);
        assertThat(pending).extracting(OutboxEvent::getId).isSorted();
        assertThat(pending).extracting(OutboxEvent::getId).doesNotContain(oldest.getId());
    }

    // ---------------------------------------------------------------- helpers

    private long createAccount(String name, String balance) {
        Account account = new Account(name);
        account.setBalance(new BigDecimal(balance));
        return accountRepository.save(account).getId();
    }

    private TransferRequest request(long from, long to, String amount, String ref, String description) {
        return new TransferRequest(from, to, new BigDecimal(amount), ref, description);
    }
}
