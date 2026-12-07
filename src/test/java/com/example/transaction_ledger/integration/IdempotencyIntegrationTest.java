package com.example.transaction_ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.transaction_ledger.dto.request.TransferRequest;
import com.example.transaction_ledger.dto.response.TransferResponse;
import com.example.transaction_ledger.entity.Account;
import com.example.transaction_ledger.exception.DuplicateReferenceException;
import com.example.transaction_ledger.exception.InsufficientFundsException;
import com.example.transaction_ledger.service.TransferService;
import com.example.transaction_ledger.support.AbstractIntegrationTest;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * INTEGRATION TEST: idempotent transfers.
 *
 * The rule being tested (same referenceId):
 *   - same request       -> return the ORIGINAL result, move NO money again
 *   - different request  -> DuplicateReferenceException (HTTP 409)
 *   - first attempt failed (nothing saved) -> a retry is processed normally
 */
class IdempotencyIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    TransferService transferService;

    // ----------------------------------------------------------- same request

    @Test
    void retryWithSameRequest_returnsOriginalResult_andMovesMoneyOnlyOnce() {
        long a = createAccount("A", "500.00");
        long b = createAccount("B", "0.00");
        TransferRequest request = request(a, b, "50.00", "IDEM-1", "rent");

        TransferResponse first = transferService.transferAmount(request);
        TransferResponse retry = transferService.transferAmount(request);   // client retries

        assertThat(retry.status()).isEqualTo("COMPLETED");
        assertThat(retry.fromAccountId()).isEqualTo(first.fromAccountId());
        assertThat(retry.toAccountId()).isEqualTo(first.toAccountId());
        assertThat(retry.referenceId()).isEqualTo("IDEM-1");
        assertThat(retry.amount()).isEqualByComparingTo(first.amount());
        assertThat(retry.message()).isEqualTo(first.message());

        assertThat(balanceOf(a)).isEqualByComparingTo("450.00");   // debited ONCE
        assertThat(balanceOf(b)).isEqualByComparingTo("50.00");    // credited ONCE
        assertThat(transactionRepository.count()).isEqualTo(2);    // 1 debit + 1 credit, no extras
    }

    @Test
    void retryIsStillReplayed_evenIfTheSenderCanNoLongerAffordIt() {
        long a = createAccount("A", "100.00");
        long b = createAccount("B", "0.00");
        TransferRequest request = request(a, b, "100.00", "IDEM-2", "all of it");

        transferService.transferAmount(request);               // sender is now at 0.00
        TransferResponse retry = transferService.transferAmount(request);

        assertThat(retry.status()).isEqualTo("COMPLETED");     // NOT an InsufficientFundsException
        assertThat(balanceOf(a)).isEqualByComparingTo("0.00");
        assertThat(balanceOf(b)).isEqualByComparingTo("100.00");
        assertThat(transactionRepository.count()).isEqualTo(2);
    }

    @Test
    void tenIdenticalRequestsAtTheSameTime_allSucceed_andMoneyMovesOnce() throws Exception {
        long a = createAccount("A", "1000.00");
        long b = createAccount("B", "0.00");
        TransferRequest request = request(a, b, "100.00", "IDEM-3", "parallel");

        ExecutorService pool = Executors.newFixedThreadPool(10);
        try {
            CountDownLatch ready = new CountDownLatch(10);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<TransferResponse>> futures = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return transferService.transferAmount(request);
                }));
            }
            ready.await();
            go.countDown();

            for (Future<TransferResponse> future : futures) {
                // get() rethrows if a task failed, which fails the test
                assertThat(future.get(60, TimeUnit.SECONDS).status()).isEqualTo("COMPLETED");
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(balanceOf(a)).isEqualByComparingTo("900.00");
        assertThat(balanceOf(b)).isEqualByComparingTo("100.00");
        assertThat(transactionRepository.count()).isEqualTo(2);
    }

    // ------------------------------------------------------- different request

    @Test
    void sameReferenceWithDifferentAmount_isRejected_andNothingExtraMoves() {
        long a = createAccount("A", "500.00");
        long b = createAccount("B", "0.00");
        transferService.transferAmount(request(a, b, "50.00", "IDEM-4", "rent"));

        assertThatThrownBy(() -> transferService.transferAmount(request(a, b, "75.00", "IDEM-4", "rent")))
                .isInstanceOf(DuplicateReferenceException.class);

        assertThat(balanceOf(a)).isEqualByComparingTo("450.00");
        assertThat(balanceOf(b)).isEqualByComparingTo("50.00");
        assertThat(transactionRepository.count()).isEqualTo(2);
    }

    @Test
    void sameReferenceWithDifferentDestination_isRejected() {
        long a = createAccount("A", "500.00");
        long b = createAccount("B", "0.00");
        long c = createAccount("C", "0.00");
        transferService.transferAmount(request(a, b, "50.00", "IDEM-5", "rent"));

        assertThatThrownBy(() -> transferService.transferAmount(request(a, c, "50.00", "IDEM-5", "rent")))
                .isInstanceOf(DuplicateReferenceException.class);

        assertThat(balanceOf(c)).isEqualByComparingTo("0.00");
        assertThat(transactionRepository.count()).isEqualTo(2);
    }

    @Test
    void sameReferenceInTheOppositeDirection_isRejected() {
        long a = createAccount("A", "500.00");
        long b = createAccount("B", "500.00");
        transferService.transferAmount(request(a, b, "50.00", "IDEM-6", "rent"));

        assertThatThrownBy(() -> transferService.transferAmount(request(b, a, "50.00", "IDEM-6", "rent")))
                .isInstanceOf(DuplicateReferenceException.class);

        assertThat(balanceOf(a)).isEqualByComparingTo("450.00");
        assertThat(balanceOf(b)).isEqualByComparingTo("550.00");
    }

    // ------------------------------------------------- failed attempts

    @Test
    void aFailedAttemptIsNotRemembered_soTheSameReferenceCanBeRetriedLater() {
        long a = createAccount("A", "10.00");
        long b = createAccount("B", "0.00");
        TransferRequest request = request(a, b, "50.00", "IDEM-7", "rent");

        assertThatThrownBy(() -> transferService.transferAmount(request))
                .isInstanceOf(InsufficientFundsException.class);
        assertThat(transactionRepository.count()).isZero();     // nothing was recorded

        topUp(a, "100.00");                                      // sender now has 110.00
        TransferResponse retry = transferService.transferAmount(request);

        assertThat(retry.status()).isEqualTo("COMPLETED");
        assertThat(balanceOf(a)).isEqualByComparingTo("60.00");
        assertThat(balanceOf(b)).isEqualByComparingTo("50.00");
    }

    // ----------------------------------------------------------------- helpers

    private long createAccount(String name, String balance) {
        Account account = new Account(name);
        account.setBalance(new BigDecimal(balance));
        return accountRepository.save(account).getId();
    }

    private void topUp(long accountId, String amount) {
        Account account = accountRepository.findById(accountId).orElseThrow();
        account.setBalance(account.getBalance().add(new BigDecimal(amount)));
        accountRepository.save(account);
    }

    private BigDecimal balanceOf(long accountId) {
        return accountRepository.findById(accountId).orElseThrow().getBalance();
    }

    private TransferRequest request(long from, long to, String amount, String ref, String description) {
        return new TransferRequest(from, to, new BigDecimal(amount), ref, description);
    }
}