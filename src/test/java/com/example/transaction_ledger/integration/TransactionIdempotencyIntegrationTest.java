package com.example.transaction_ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.transaction_ledger.entity.Account;
import com.example.transaction_ledger.entity.LedgerTransactions;
import com.example.transaction_ledger.entity.TransactionType;
import com.example.transaction_ledger.exception.DuplicateReferenceException;
import com.example.transaction_ledger.exception.InsufficientFundsException;
import com.example.transaction_ledger.service.TransactionService;
import com.example.transaction_ledger.support.AbstractIntegrationTest;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * INTEGRATION TEST: idempotent credit/debit transactions (TransactionService.createTransaction).
 *
 * Same referenceId on the same account:
 *   - same request       -> return the ORIGINAL ledger entry, change nothing
 *   - different request  -> DuplicateReferenceException (HTTP 409)
 *   - first attempt failed (nothing saved) -> a retry is processed normally
 * The same referenceId on a DIFFERENT account is allowed (references are unique per account).
 */
class TransactionIdempotencyIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    TransactionService transactionService;

    // ----------------------------------------------------------- same request

    @Test
    void retryOfACredit_returnsTheOriginalEntry_andCreditsOnlyOnce() {
        long a = createAccount("A", "100.00");

        LedgerTransactions first = credit(a, "50.00", "salary", "TX-1");
        LedgerTransactions retry = credit(a, "50.00", "salary", "TX-1");   // client retries

        assertThat(retry.getId()).isEqualTo(first.getId());                 // the very same ledger entry
        assertThat(retry.getBalanceAfterTransaction()).isEqualByComparingTo("150.00");
        assertThat(balanceOf(a)).isEqualByComparingTo("150.00");            // credited ONCE
        assertThat(transactionRepository.count()).isEqualTo(1);
    }

    @Test
    void retryReturnsTheOriginalBalanceAfter_evenIfLaterTransactionsChangedTheBalance() {
        long a = createAccount("A", "100.00");

        LedgerTransactions first = credit(a, "50.00", "salary", "TX-2");    // balance 150.00
        credit(a, "20.00", "bonus", "TX-3");                                 // balance 170.00
        LedgerTransactions retry = credit(a, "50.00", "salary", "TX-2");    // retry of the first one

        assertThat(retry.getId()).isEqualTo(first.getId());
        assertThat(retry.getBalanceAfterTransaction()).isEqualByComparingTo("150.00"); // as it was, not 170
        assertThat(balanceOf(a)).isEqualByComparingTo("170.00");
        assertThat(transactionRepository.count()).isEqualTo(2);
    }

    @Test
    void retryOfADebit_isStillReplayed_evenIfTheAccountIsNowEmpty() {
        long a = createAccount("A", "100.00");

        LedgerTransactions first = debit(a, "100.00", "close out", "TX-4");  // balance now 0.00
        LedgerTransactions retry = debit(a, "100.00", "close out", "TX-4");  // NOT insufficient funds

        assertThat(retry.getId()).isEqualTo(first.getId());
        assertThat(balanceOf(a)).isEqualByComparingTo("0.00");
        assertThat(transactionRepository.count()).isEqualTo(1);
    }

    @Test
    void tenIdenticalRequestsAtTheSameTime_allSucceed_withTheSameEntry_andCreditOnce() throws Exception {
        long a = createAccount("A", "100.00");

        ExecutorService pool = Executors.newFixedThreadPool(10);
        Set<Long> entryIds = new HashSet<>();
        try {
            CountDownLatch ready = new CountDownLatch(10);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<LedgerTransactions>> futures = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return credit(a, "10.00", "parallel", "TX-5");
                }));
            }
            ready.await();
            go.countDown();

            for (Future<LedgerTransactions> future : futures) {
                // get() rethrows if a task failed, which fails the test
                entryIds.add(future.get(60, TimeUnit.SECONDS).getId());
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(entryIds).hasSize(1);                                    // everyone got the same entry
        assertThat(balanceOf(a)).isEqualByComparingTo("110.00");            // credited exactly once
        assertThat(transactionRepository.count()).isEqualTo(1);
    }

    // ------------------------------------------------------- different request

    @Test
    void sameReferenceWithDifferentAmount_isRejected() {
        long a = createAccount("A", "100.00");
        credit(a, "50.00", "salary", "TX-6");

        assertThatThrownBy(() -> credit(a, "60.00", "salary", "TX-6"))
                .isInstanceOf(DuplicateReferenceException.class);

        assertThat(balanceOf(a)).isEqualByComparingTo("150.00");
        assertThat(transactionRepository.count()).isEqualTo(1);
    }

    @Test
    void sameReferenceWithDifferentType_isRejected() {
        long a = createAccount("A", "100.00");
        credit(a, "50.00", "salary", "TX-7");

        assertThatThrownBy(() -> debit(a, "50.00", "salary", "TX-7"))
                .isInstanceOf(DuplicateReferenceException.class);

        assertThat(balanceOf(a)).isEqualByComparingTo("150.00");
    }

    @Test
    void sameReferenceWithDifferentDescription_isRejected() {
        long a = createAccount("A", "100.00");
        credit(a, "50.00", "salary", "TX-8");

        assertThatThrownBy(() -> credit(a, "50.00", "something else", "TX-8"))
                .isInstanceOf(DuplicateReferenceException.class);

        assertThat(balanceOf(a)).isEqualByComparingTo("150.00");
    }

    // ----------------------------------------------------- scope and failures

    @Test
    void theSameReferenceOnADifferentAccount_isAllowed() {
        long a = createAccount("A", "0.00");
        long b = createAccount("B", "0.00");

        credit(a, "10.00", "x", "SHARED");
        credit(b, "10.00", "x", "SHARED");     // uniqueness is per account

        assertThat(balanceOf(a)).isEqualByComparingTo("10.00");
        assertThat(balanceOf(b)).isEqualByComparingTo("10.00");
        assertThat(transactionRepository.count()).isEqualTo(2);
    }

    @Test
    void aFailedAttemptIsNotRemembered_soTheSameReferenceCanBeRetriedLater() {
        long a = createAccount("A", "10.00");

        assertThatThrownBy(() -> debit(a, "50.00", "rent", "TX-9"))
                .isInstanceOf(InsufficientFundsException.class);
        assertThat(transactionRepository.count()).isZero();                  // nothing was recorded

        topUp(a, "100.00");                                                  // balance now 110.00
        LedgerTransactions retry = debit(a, "50.00", "rent", "TX-9");

        assertThat(retry.getBalanceAfterTransaction()).isEqualByComparingTo("60.00");
        assertThat(balanceOf(a)).isEqualByComparingTo("60.00");
    }

    // ----------------------------------------------------------------- helpers

    private LedgerTransactions credit(long accountId, String amount, String description, String ref) {
        return transactionService.createTransaction(
                accountId, TransactionType.CREDIT, new BigDecimal(amount), description, ref);
    }

    private LedgerTransactions debit(long accountId, String amount, String description, String ref) {
        return transactionService.createTransaction(
                accountId, TransactionType.DEBIT, new BigDecimal(amount), description, ref);
    }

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
}