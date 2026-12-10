package com.example.transaction_ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.example.transaction_ledger.dto.request.TransferRequest;
import com.example.transaction_ledger.entity.Account;
import com.example.transaction_ledger.entity.OutboxEvent;
import com.example.transaction_ledger.repository.OutboxEventRepository;
import com.example.transaction_ledger.service.OutboxService;
import com.example.transaction_ledger.service.TransferService;
import com.example.transaction_ledger.support.AbstractIntegrationTest;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * INTEGRATION TEST: the outbox write and the transfer succeed or fail TOGETHER.
 *
 * Here the OutboxService is replaced by a mock that always fails (@MockitoBean), which simulates
 * "the event could not be saved". The transfer must then be rolled back completely: no money moves.
 * This is the guarantee that makes the outbox pattern worth using.
 */
class OutboxAtomicityIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    TransferService transferService;

    @MockitoBean
    OutboxService outboxService;


    @Test
    void ifTheEventCannotBeRecorded_theWholeTransferIsRolledBack() {
        long a = createAccount("A", "500.00");
        long b = createAccount("B", "0.00");
        when(outboxService.recordTransferCompleted(any()))
                .thenThrow(new IllegalStateException("outbox unavailable"));

        assertThatThrownBy(() -> transferService.transferAmount(
                new TransferRequest(a, b, new BigDecimal("50.00"), "ATOM-1", "rent")))
                .isInstanceOf(IllegalStateException.class);

        // Nothing was committed: balances unchanged, no ledger entries, no events
        assertThat(accountRepository.findById(a).orElseThrow().getBalance()).isEqualByComparingTo("500.00");
        assertThat(accountRepository.findById(b).orElseThrow().getBalance()).isEqualByComparingTo("0.00");
        assertThat(transactionRepository.count()).isZero();
        assertThat(outboxEventRepository.findAll()).extracting(OutboxEvent::getId).isEmpty();
    }

    private long createAccount(String name, String balance) {
        Account account = new Account(name);
        account.setBalance(new BigDecimal(balance));
        return accountRepository.save(account).getId();
    }
}
