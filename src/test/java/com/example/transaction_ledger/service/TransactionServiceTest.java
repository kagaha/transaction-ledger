package com.example.transaction_ledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.transaction_ledger.entity.Account;
import com.example.transaction_ledger.entity.LedgerTransactions;
import com.example.transaction_ledger.entity.TransactionType;
import com.example.transaction_ledger.exception.AccountNotFoundException;
import com.example.transaction_ledger.exception.DuplicateReferenceException;
import com.example.transaction_ledger.exception.InsufficientFundsException;
import com.example.transaction_ledger.repository.AccountRepository;
import com.example.transaction_ledger.repository.TransactionRepository;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

@ExtendWith(MockitoExtension.class)
class TransactionServiceTest {

    private static final Long ACCOUNT_ID = 1L;

    @Mock AccountRepository accountRepository;
    @Mock TransactionRepository transactionRepository;

    @InjectMocks TransactionService transactionService;

    // Builds an Account with a given balance (uses Account's no-arg constructor + Lombok setter).
    private Account accountWithBalance(String balance) {
        Account account = new Account();
        account.setBalance(new BigDecimal(balance));
        return account;
    }

    // A ledger entry as it would already exist in the database.
    private LedgerTransactions existingEntry(TransactionType type, String amount, String description, String ref) {
        return new LedgerTransactions(
                ACCOUNT_ID, type, new BigDecimal(amount), description, ref, new BigDecimal("0.00"));
    }

    // ======================= createTransaction =======================
    @Nested
    class CreateTransaction {

        @BeforeEach
        void echoSavedEntities() {
            // make save() return whatever it was given, like a real repository
            lenient().when(transactionRepository.save(any(LedgerTransactions.class)))
                    .thenAnswer(inv -> inv.getArgument(0));
        }

        @Test
        void credit_increasesBalance_andSavesTransactionWithBalanceAfter() {
            Account account = accountWithBalance("100.00");
            when(accountRepository.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(account));
            when(transactionRepository.findByAccountIdAndReferenceId(ACCOUNT_ID, "REF-1")).thenReturn(Optional.empty());

            LedgerTransactions result = transactionService.createTransaction(
                    ACCOUNT_ID, TransactionType.CREDIT, new BigDecimal("50.00"), "salary", "REF-1");

            assertThat(account.getBalance()).isEqualByComparingTo("150.00");
            verify(accountRepository).save(account);

            ArgumentCaptor<LedgerTransactions> captor = ArgumentCaptor.forClass(LedgerTransactions.class);
            verify(transactionRepository).save(captor.capture());
            LedgerTransactions saved = captor.getValue();
            assertThat(saved.getBalanceAfterTransaction()).isEqualByComparingTo("150.00");
            assertThat(saved.getAmount()).isEqualByComparingTo("50.00");
            assertThat(saved.getType()).isEqualTo(TransactionType.CREDIT);
            assertThat(saved.getReferenceId()).isEqualTo("REF-1");
            assertThat(result).isSameAs(saved);
        }

        @Test
        void debit_decreasesBalance() {
            Account account = accountWithBalance("100.00");
            when(accountRepository.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(account));
            when(transactionRepository.findByAccountIdAndReferenceId(ACCOUNT_ID, "REF-2")).thenReturn(Optional.empty());

            LedgerTransactions result = transactionService.createTransaction(
                    ACCOUNT_ID, TransactionType.DEBIT, new BigDecimal("30.00"), "rent", "REF-2");

            assertThat(account.getBalance()).isEqualByComparingTo("70.00");
            assertThat(result.getBalanceAfterTransaction()).isEqualByComparingTo("70.00");
        }

        @Test
        void debit_ofExactBalance_isAllowed_andLeavesZero() {
            Account account = accountWithBalance("100.00");
            when(accountRepository.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(account));
            when(transactionRepository.findByAccountIdAndReferenceId(ACCOUNT_ID, "REF-3")).thenReturn(Optional.empty());

            transactionService.createTransaction(
                    ACCOUNT_ID, TransactionType.DEBIT, new BigDecimal("100.00"), "close out", "REF-3");

            assertThat(account.getBalance()).isEqualByComparingTo("0.00");
        }

        @Test
        void debit_withInsufficientFunds_throws_andSavesNothing() {
            Account account = accountWithBalance("100.00");
            when(accountRepository.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(account));
            when(transactionRepository.findByAccountIdAndReferenceId(ACCOUNT_ID, "REF-4")).thenReturn(Optional.empty());

            assertThatThrownBy(() -> transactionService.createTransaction(
                    ACCOUNT_ID, TransactionType.DEBIT, new BigDecimal("100.01"), "too much", "REF-4"))
                    .isInstanceOf(InsufficientFundsException.class);

            assertThat(account.getBalance()).isEqualByComparingTo("100.00");
            verify(accountRepository, never()).save(any());
            verify(transactionRepository, never()).save(any());
        }

        @Test
        void accountNotFound_throws_andTouchesNothingElse() {
            when(accountRepository.findByIdForUpdate(99L)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> transactionService.createTransaction(
                    99L, TransactionType.CREDIT, new BigDecimal("10.00"), "x", "REF-5"))
                    .isInstanceOf(AccountNotFoundException.class);

            verifyNoInteractions(transactionRepository);
            verify(accountRepository, never()).save(any());
        }

        @Test
        void sameReferenceButDifferentRequest_throwsDuplicate_andChangesNothing() {
            Account account = accountWithBalance("100.00");
            when(accountRepository.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(account));
            // The reference was used before for a CREDIT of 99.00 ...
            when(transactionRepository.findByAccountIdAndReferenceId(ACCOUNT_ID, "REF-6"))
                    .thenReturn(Optional.of(existingEntry(TransactionType.CREDIT, "99.00", "x", "REF-6")));

            // ... but this request, with the same reference, is a CREDIT of 10.00.
            assertThatThrownBy(() -> transactionService.createTransaction(
                    ACCOUNT_ID, TransactionType.CREDIT, new BigDecimal("10.00"), "x", "REF-6"))
                    .isInstanceOf(DuplicateReferenceException.class);

            assertThat(account.getBalance()).isEqualByComparingTo("100.00");
            verify(accountRepository, never()).save(any());
            verify(transactionRepository, never()).save(any());
        }

        @Test
        void retryOfTheSameRequest_returnsTheOriginalEntry_andChangesNothing() {
            Account account = accountWithBalance("150.00");   // balance AFTER the original credit of 50.00
            LedgerTransactions original = existingEntry(TransactionType.CREDIT, "50.00", "salary", "REF-8");
            when(accountRepository.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(account));
            when(transactionRepository.findByAccountIdAndReferenceId(ACCOUNT_ID, "REF-8"))
                    .thenReturn(Optional.of(original));

            // The client sends exactly the same request again.
            LedgerTransactions result = transactionService.createTransaction(
                    ACCOUNT_ID, TransactionType.CREDIT, new BigDecimal("50.00"), "salary", "REF-8");

            assertThat(result).isSameAs(original);            // the original entry comes back
            assertThat(account.getBalance()).isEqualByComparingTo("150.00");
            verify(accountRepository, never()).save(any());
            verify(transactionRepository, never()).save(any());
        }

        @Test
        void retryOfADebit_isReplayed_evenIfBalanceIsNowTooLow() {
            Account account = accountWithBalance("0.00");     // the original debit emptied the account
            LedgerTransactions original = existingEntry(TransactionType.DEBIT, "100.00", "close out", "REF-9");
            when(accountRepository.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(account));
            when(transactionRepository.findByAccountIdAndReferenceId(ACCOUNT_ID, "REF-9"))
                    .thenReturn(Optional.of(original));

            LedgerTransactions result = transactionService.createTransaction(
                    ACCOUNT_ID, TransactionType.DEBIT, new BigDecimal("100.00"), "close out", "REF-9");

            assertThat(result).isSameAs(original);            // NOT an InsufficientFundsException
            assertThat(account.getBalance()).isEqualByComparingTo("0.00");
            verify(transactionRepository, never()).save(any());
        }

        @Test
        void usesLockingQuery_notPlainFindById() {
            Account account = accountWithBalance("100.00");
            when(accountRepository.findByIdForUpdate(ACCOUNT_ID)).thenReturn(Optional.of(account));
            when(transactionRepository.findByAccountIdAndReferenceId(ACCOUNT_ID, "REF-7")).thenReturn(Optional.empty());

            transactionService.createTransaction(
                    ACCOUNT_ID, TransactionType.CREDIT, new BigDecimal("1.00"), "x", "REF-7");

            verify(accountRepository).findByIdForUpdate(ACCOUNT_ID);
            verify(accountRepository, never()).findById(anyLong());
        }
    }

    // ========================= getTransactions =========================
    @Nested
    class GetTransactions {

        @Test
        void accountNotFound_throws_andDoesNotQueryTransactions() {
            when(accountRepository.existsById(99L)).thenReturn(false);

            assertThatThrownBy(() -> transactionService.getTransactions(99L, null, 0, 10))
                    .isInstanceOf(AccountNotFoundException.class);

            verifyNoInteractions(transactionRepository);
        }

        @Test
        void noTypeFilter_usesFindByAccountId_withPageAndSort() {
            when(accountRepository.existsById(ACCOUNT_ID)).thenReturn(true);
            Page<LedgerTransactions> expected = new PageImpl<>(List.of());
            when(transactionRepository.findByAccountId(any(), any(Pageable.class))).thenReturn(expected);

            Page<LedgerTransactions> result = transactionService.getTransactions(ACCOUNT_ID, null, 2, 25);

            ArgumentCaptor<Pageable> captor = ArgumentCaptor.forClass(Pageable.class);
            verify(transactionRepository).findByAccountId(eq(ACCOUNT_ID), captor.capture());
            verify(transactionRepository, never()).findByAccountIdAndType(any(), any(), any());

            Pageable pageable = captor.getValue();
            assertThat(pageable.getPageNumber()).isEqualTo(2);
            assertThat(pageable.getPageSize()).isEqualTo(25);
            assertThat(pageable.getSort().getOrderFor("createdAt").getDirection()).isEqualTo(Sort.Direction.DESC);
            assertThat(pageable.getSort().getOrderFor("id").getDirection()).isEqualTo(Sort.Direction.DESC);
            assertThat(result).isSameAs(expected);
        }

        @Test
        void withTypeFilter_usesFindByAccountIdAndType() {
            when(accountRepository.existsById(ACCOUNT_ID)).thenReturn(true);
            Page<LedgerTransactions> expected = new PageImpl<>(List.of());
            when(transactionRepository.findByAccountIdAndType(any(), any(), any(Pageable.class))).thenReturn(expected);

            Page<LedgerTransactions> result =
                    transactionService.getTransactions(ACCOUNT_ID, TransactionType.DEBIT, 0, 10);

            verify(transactionRepository).findByAccountIdAndType(
                    eq(ACCOUNT_ID), eq(TransactionType.DEBIT), any(Pageable.class));
            verify(transactionRepository, never()).findByAccountId(any(), any());
            assertThat(result).isSameAs(expected);
        }
    }
}