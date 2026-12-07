package com.example.transaction_ledger.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.transaction_ledger.dto.request.TransferRequest;
import com.example.transaction_ledger.entity.Account;
import com.example.transaction_ledger.entity.LedgerTransactions;
import com.example.transaction_ledger.entity.TransactionType;
import com.example.transaction_ledger.exception.DuplicateReferenceException;
import com.example.transaction_ledger.exception.InsufficientFundsException;
import com.example.transaction_ledger.service.TransactionService;
import com.example.transaction_ledger.service.TransferService;
import com.example.transaction_ledger.support.AbstractIntegrationTest;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * INTEGRATION TEST: concurrency.
 *
 * These tests call the real services from many threads at the same instant, against a real MySQL
 * (Testcontainers). They prove that the row locking really prevents lost updates, overdrafts,
 * duplicate references and deadlocks. Mocks cannot prove any of this.
 *
 * How it works: runConcurrently(...) starts all tasks, holds them at a "starting gate" (a latch),
 * then releases them together so they really collide. Each task returns null on success or the
 * exception it threw, so tests can count successes and failures.
 */
class ConcurrencyIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    TransferService transferService;

    @Autowired
    TransactionService transactionService;

    // ================================================================ transfers

    @RepeatedTest(5)
    void oppositeTransfers_neverDeadlock_andBalancesStayCorrect() throws Exception {
        long a = createAccount("A", "1000.00");
        long b = createAccount("B", "1000.00");

        // 10 transfers A->B and 10 transfers B->A, all at once. Equal amounts, so net change is zero.
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            tasks.add(transfer(a, b, "10.00", "AB-" + i));
            tasks.add(transfer(b, a, "10.00", "BA-" + i));
        }

        List<Throwable> outcomes = runConcurrently(tasks);

        assertThat(errors(outcomes)).as("no task should fail (a deadlock would show up here)").isEmpty();
        assertThat(balanceOf(a)).isEqualByComparingTo("1000.00");
        assertThat(balanceOf(b)).isEqualByComparingTo("1000.00");
        assertThat(transactionRepository.count()).isEqualTo(40); // 20 transfers x (1 debit + 1 credit)
    }

    @RepeatedTest(5)
    void transfers_cannotOverdrawAnAccount() throws Exception {
        long a = createAccount("A", "100.00");
        long b = createAccount("B", "0.00");

        // 10 transfers of 50.00 from an account holding 100.00: exactly 2 can succeed.
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            tasks.add(transfer(a, b, "50.00", "OD-" + i));
        }

        List<Throwable> outcomes = runConcurrently(tasks);

        assertThat(successes(outcomes)).isEqualTo(2);
        assertThat(count(outcomes, InsufficientFundsException.class)).isEqualTo(8);
        assertThat(errorsExcept(outcomes, InsufficientFundsException.class)).isEmpty();
        assertThat(balanceOf(a)).isEqualByComparingTo("0.00");
        assertThat(balanceOf(b)).isEqualByComparingTo("100.00");
        assertThat(transactionRepository.count()).isEqualTo(4); // 2 transfers x 2 entries
    }

    @Test
    void transfers_withSameReference_moveMoneyOnlyOnce() throws Exception {
        long a = createAccount("A", "1000.00");
        long b = createAccount("B", "0.00");

        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            tasks.add(transfer(a, b, "100.00", "SAME-T"));
        }

        List<Throwable> outcomes = runConcurrently(tasks);

        // Whatever the API decides to answer to the repeats (today: DuplicateReferenceException,
        // later: replay of the first result), money must move exactly once.
        assertThat(successes(outcomes)).isGreaterThanOrEqualTo(1);
        assertThat(errorsExcept(outcomes, DuplicateReferenceException.class)).isEmpty();
        assertThat(balanceOf(a)).isEqualByComparingTo("900.00");
        assertThat(balanceOf(b)).isEqualByComparingTo("100.00");
        assertThat(transactionRepository.count()).isEqualTo(2);
    }

    // ============================================================ transactions

    @RepeatedTest(5)
    void debits_cannotOverdrawAnAccount() throws Exception {
        long a = createAccount("A", "100.00");

        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            tasks.add(transaction(a, TransactionType.DEBIT, "50.00", "DB-" + i));
        }

        List<Throwable> outcomes = runConcurrently(tasks);

        assertThat(successes(outcomes)).isEqualTo(2);
        assertThat(count(outcomes, InsufficientFundsException.class)).isEqualTo(8);
        assertThat(errorsExcept(outcomes, InsufficientFundsException.class)).isEmpty();
        assertThat(balanceOf(a)).isEqualByComparingTo("0.00");
        assertThat(transactionRepository.count()).isEqualTo(2);
    }

    @Test
    void parallelCredits_areAllCounted_noLostUpdates() throws Exception {
        long a = createAccount("A", "0.00");

        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            tasks.add(transaction(a, TransactionType.CREDIT, "5.00", "CR-" + i));
        }

        List<Throwable> outcomes = runConcurrently(tasks);

        assertThat(errors(outcomes)).isEmpty();
        assertThat(balanceOf(a)).isEqualByComparingTo("100.00"); // 20 x 5.00, nothing lost
        assertThat(transactionRepository.count()).isEqualTo(20);
    }

    @Test
    void transactions_withSameReference_areAppliedOnlyOnce() throws Exception {
        long a = createAccount("A", "100.00");

        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            tasks.add(transaction(a, TransactionType.CREDIT, "10.00", "SAME-C"));
        }

        List<Throwable> outcomes = runConcurrently(tasks);

        assertThat(successes(outcomes)).isGreaterThanOrEqualTo(1);
        assertThat(errorsExcept(outcomes, DuplicateReferenceException.class)).isEmpty();
        assertThat(balanceOf(a)).isEqualByComparingTo("110.00"); // credited exactly once
        assertThat(transactionRepository.count()).isEqualTo(1);
    }

    // ============================================================ whole ledger

    @Test
    void mixedWorkload_keepsEveryAccountsLedgerConsistent() throws Exception {
        BigDecimal initial = new BigDecimal("1000.00");
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            ids.add(createAccount("ACC-" + i, "1000.00"));
        }

        // 40 random operations (transfers, credits, debits) across 4 accounts, all at once.
        // Fixed seed (42) so a failure can be reproduced.
        Random random = new Random(42);
        List<Callable<Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            String amount = (1 + random.nextInt(20)) + ".00";
            String ref = "MIX-" + i;
            int kind = random.nextInt(3);
            if (kind == 0) {
                int from = random.nextInt(ids.size());
                int to = (from + 1 + random.nextInt(ids.size() - 1)) % ids.size(); // never equal to 'from'
                tasks.add(transfer(ids.get(from), ids.get(to), amount, ref));
            } else if (kind == 1) {
                tasks.add(transaction(ids.get(random.nextInt(ids.size())), TransactionType.CREDIT, amount, ref));
            } else {
                tasks.add(transaction(ids.get(random.nextInt(ids.size())), TransactionType.DEBIT, amount, ref));
            }
        }

        List<Throwable> outcomes = runConcurrently(tasks);

        assertThat(errorsExcept(outcomes, InsufficientFundsException.class)).isEmpty();

        // The ledger's own history must add up for every account:
        //   starting balance +/- each entry (in order) == that entry's recorded balance-after,
        //   and the final result == the account's current balance.
        Map<Long, List<LedgerTransactions>> byAccount = transactionRepository.findAll().stream()
                .collect(Collectors.groupingBy(LedgerTransactions::getAccountId));

        for (long id : ids) {
            List<LedgerTransactions> entries = byAccount.getOrDefault(id, List.of()).stream()
                    .sorted(Comparator.comparing(LedgerTransactions::getId))
                    .toList();

            BigDecimal running = initial;
            for (LedgerTransactions entry : entries) {
                running = entry.getType() == TransactionType.CREDIT
                        ? running.add(entry.getAmount())
                        : running.subtract(entry.getAmount());
                assertThat(entry.getBalanceAfterTransaction())
                        .as("balance-after of entry %d on account %d", entry.getId(), id)
                        .isEqualByComparingTo(running);
            }
            assertThat(balanceOf(id))
                    .as("final balance of account %d", id)
                    .isEqualByComparingTo(running);
            assertThat(balanceOf(id)).isGreaterThanOrEqualTo(BigDecimal.ZERO);
        }
    }

    // ================================================================= helpers

    private long createAccount(String name, String balance) {
        Account account = new Account(name);
        account.setBalance(new BigDecimal(balance));
        return accountRepository.save(account).getId();
    }

    private BigDecimal balanceOf(long accountId) {
        return accountRepository.findById(accountId).orElseThrow().getBalance();
    }

    private Callable<Object> transfer(long from, long to, String amount, String ref) {
        return () -> transferService.transferAmount(
                new TransferRequest(from, to, new BigDecimal(amount), ref, "concurrency test"));
    }

    private Callable<Object> transaction(long accountId, TransactionType type, String amount, String ref) {
        return () -> transactionService.createTransaction(
                accountId, type, new BigDecimal(amount), "concurrency test", ref);
    }

    /**
     * Runs all tasks at the same instant. Returns one entry per task, in order:
     * null if the task succeeded, otherwise the exception it threw.
     * If anything hangs (for example a deadlock) the 60-second wait fails the test.
     */
    private List<Throwable> runConcurrently(List<Callable<Object>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        try {
            CountDownLatch ready = new CountDownLatch(tasks.size()); // every thread is waiting at the gate
            CountDownLatch go = new CountDownLatch(1);               // the starting gun
            List<Future<Throwable>> futures = new ArrayList<>();

            for (Callable<Object> task : tasks) {
                futures.add(pool.submit((Callable<Throwable>) () -> {
                    ready.countDown();
                    go.await();
                    try {
                        task.call();
                        return null;
                    } catch (Throwable t) {
                        return t;
                    }
                }));
            }

            ready.await();
            go.countDown();

            List<Throwable> outcomes = new ArrayList<>();
            for (Future<Throwable> future : futures) {
                outcomes.add(future.get(60, TimeUnit.SECONDS));
            }
            return outcomes;
        } finally {
            pool.shutdownNow();
        }
    }

    private long successes(List<Throwable> outcomes) {
        return outcomes.stream().filter(Objects::isNull).count();
    }

    private long count(List<Throwable> outcomes, Class<? extends Throwable> type) {
        return outcomes.stream().filter(type::isInstance).count();
    }

    /** Every task that failed, whatever the reason. */
    private List<Throwable> errors(List<Throwable> outcomes) {
        return outcomes.stream().filter(Objects::nonNull).toList();
    }

    /** Failures other than the one kind we consider normal for the scenario. */
    private List<Throwable> errorsExcept(List<Throwable> outcomes, Class<? extends Throwable> allowed) {
        return outcomes.stream()
                .filter(Objects::nonNull)
                .filter(t -> !allowed.isInstance(t))
                .toList();
    }
}