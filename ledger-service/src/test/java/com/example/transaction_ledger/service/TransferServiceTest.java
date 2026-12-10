package com.example.transaction_ledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.ledger.events.TransferCompletedEvent;
import com.example.transaction_ledger.dto.request.TransferRequest;
import com.example.transaction_ledger.dto.response.TransferResponse;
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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * UNIT TEST for TransferService (money moving between two accounts).
 *
 * Tip for beginners: Mockito mocks return "empty" answers for anything you did not set up:
 *   - boolean methods return false  (so existsByAccountIdAndReferenceId(...) is "no duplicate" by default)
 *   - Optional methods return Optional.empty()  (so we MUST set up findByIdForUpdate for accounts that exist)
 */
@ExtendWith(MockitoExtension.class)
class TransferServiceTest {

    @Mock
    AccountRepository accountRepository;

    @Mock
    TransactionRepository transactionRepository;

    @Mock
    OutboxService outboxService;

    @InjectMocks
    TransferService transferService;

    // ------------------------------------------------------------------ helpers

    private Account accountWithBalance(String balance) {
        Account account = new Account();
        account.setBalance(new BigDecimal(balance));
        return account;
    }

    private TransferRequest request(Long from, Long to, String amount, String ref) {
        return new TransferRequest(from, to, new BigDecimal(amount), ref, "rent");
    }

    // A ledger entry as it would already exist in the database.
    private LedgerTransactions entry(Long accountId, TransactionType type, String amount, String description, String ref) {
        return new LedgerTransactions(accountId, type, new BigDecimal(amount), description, ref, new BigDecimal("0.00"));
    }

    // ------------------------------------------------------------- happy path

    @Test
    void transfer_movesMoney_andWritesOneDebitAndOneCreditEntry() {
        Account from = accountWithBalance("500.00");
        Account to = accountWithBalance("100.00");
        when(accountRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(from));
        when(accountRepository.findByIdForUpdate(2L)).thenReturn(Optional.of(to));

        TransferResponse response = transferService.transferAmount(request(1L, 2L, "200.00", "REF-T1"));

        // balances changed correctly
        assertThat(from.getBalance()).isEqualByComparingTo("300.00");
        assertThat(to.getBalance()).isEqualByComparingTo("300.00");

        // both accounts were saved
        verify(accountRepository).save(from);
        verify(accountRepository).save(to);

        // two ledger entries were saved: capture both and inspect them
        ArgumentCaptor<LedgerTransactions> captor = ArgumentCaptor.forClass(LedgerTransactions.class);
        verify(transactionRepository, times(2)).save(captor.capture());
        List<LedgerTransactions> saved = captor.getAllValues();

        LedgerTransactions debit = saved.get(0);   // the service saves the debit first
        assertThat(debit.getAccountId()).isEqualTo(1L);
        assertThat(debit.getType()).isEqualTo(TransactionType.DEBIT);
        assertThat(debit.getAmount()).isEqualByComparingTo("200.00");
        assertThat(debit.getBalanceAfterTransaction()).isEqualByComparingTo("300.00");
        assertThat(debit.getReferenceId()).isEqualTo("REF-T1");
        assertThat(debit.getDescription()).isEqualTo("rent");

        LedgerTransactions credit = saved.get(1);
        assertThat(credit.getAccountId()).isEqualTo(2L);
        assertThat(credit.getType()).isEqualTo(TransactionType.CREDIT);
        assertThat(credit.getAmount()).isEqualByComparingTo("200.00");
        assertThat(credit.getBalanceAfterTransaction()).isEqualByComparingTo("300.00");
        assertThat(credit.getReferenceId()).isEqualTo("REF-T1");
        assertThat(credit.getDescription()).isNull(); // the service does not copy the description to the credit side

        // response
        assertThat(response.fromAccountId()).isEqualTo(1L);
        assertThat(response.toAccountId()).isEqualTo(2L);
        assertThat(response.amount()).isEqualByComparingTo("200.00");
        assertThat(response.referenceId()).isEqualTo("REF-T1");
        assertThat(response.status()).isEqualTo("COMPLETED");

        ArgumentCaptor<TransferCompletedEvent> eventCaptor = ArgumentCaptor.forClass(TransferCompletedEvent.class);
        verify(outboxService).recordTransferCompleted(eventCaptor.capture());
        assertThat(eventCaptor.getValue().fromAccountId()).isEqualTo(1L);
        assertThat(eventCaptor.getValue().toAccountId()).isEqualTo(2L);
        assertThat(eventCaptor.getValue().referenceId()).isEqualTo("REF-T1");
    }

    @Test
    void transfer_fromHigherIdToLowerId_stillDebitsTheRightAccount() {
        // Here the sender has the HIGHER id (2). The service locks account 1 first, but must
        // still debit account 2 and credit account 1. This catches "mixed up from/to" bugs.
        Account sender = accountWithBalance("500.00");     // id 2
        Account receiver = accountWithBalance("100.00");   // id 1
        when(accountRepository.findByIdForUpdate(2L)).thenReturn(Optional.of(sender));
        when(accountRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(receiver));

        transferService.transferAmount(request(2L, 1L, "50.00", "REF-T2"));

        assertThat(sender.getBalance()).isEqualByComparingTo("450.00");
        assertThat(receiver.getBalance()).isEqualByComparingTo("150.00");

        ArgumentCaptor<LedgerTransactions> captor = ArgumentCaptor.forClass(LedgerTransactions.class);
        verify(transactionRepository, times(2)).save(captor.capture());
        LedgerTransactions debit = captor.getAllValues().get(0);
        LedgerTransactions credit = captor.getAllValues().get(1);
        assertThat(debit.getAccountId()).isEqualTo(2L);
        assertThat(debit.getType()).isEqualTo(TransactionType.DEBIT);
        assertThat(credit.getAccountId()).isEqualTo(1L);
        assertThat(credit.getType()).isEqualTo(TransactionType.CREDIT);
    }

    @Test
    void transfer_ofExactBalance_isAllowed() {
        Account from = accountWithBalance("200.00");
        Account to = accountWithBalance("0.00");
        when(accountRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(from));
        when(accountRepository.findByIdForUpdate(2L)).thenReturn(Optional.of(to));

        transferService.transferAmount(request(1L, 2L, "200.00", "REF-T3"));

        assertThat(from.getBalance()).isEqualByComparingTo("0.00");
        assertThat(to.getBalance()).isEqualByComparingTo("200.00");
    }

    // ----------------------------------------------------- deadlock protection

    @Test
    void transfer_locksAccountsInAscendingIdOrder_whenSenderHasLowerId() {
        when(accountRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(accountWithBalance("100.00")));
        when(accountRepository.findByIdForUpdate(2L)).thenReturn(Optional.of(accountWithBalance("100.00")));

        transferService.transferAmount(request(1L, 2L, "10.00", "REF-L1"));

        InOrder order = inOrder(accountRepository);          // checks the ORDER of calls
        order.verify(accountRepository).findByIdForUpdate(1L);
        order.verify(accountRepository).findByIdForUpdate(2L);
    }

    @Test
    void transfer_locksAccountsInAscendingIdOrder_whenSenderHasHigherId() {
        // Two transfers in opposite directions (A->B and B->A) must lock in the SAME order,
        // otherwise they can deadlock. So even for 2 -> 1 the lock order must be 1 then 2.
        when(accountRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(accountWithBalance("100.00")));
        when(accountRepository.findByIdForUpdate(2L)).thenReturn(Optional.of(accountWithBalance("100.00")));

        transferService.transferAmount(request(2L, 1L, "10.00", "REF-L2"));

        InOrder order = inOrder(accountRepository);
        order.verify(accountRepository).findByIdForUpdate(1L);
        order.verify(accountRepository).findByIdForUpdate(2L);
    }

    // --------------------------------------------------------------- failures

    @Test
    void transfer_toTheSameAccount_isRejected_andNothingIsTouched() {
        assertThatThrownBy(() -> transferService.transferAmount(request(1L, 1L, "10.00", "REF-S1")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Source and destination accounts must be different.");

        verifyNoInteractions(accountRepository, transactionRepository);
    }

    @Test
    void transfer_whenLowerIdAccountIsMissing_throwsAccountNotFound_andSavesNothing() {
        when(accountRepository.findByIdForUpdate(1L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> transferService.transferAmount(request(1L, 2L, "10.00", "REF-N1")))
                .isInstanceOf(AccountNotFoundException.class)
                .hasMessageContaining("1");

        verify(accountRepository, never()).save(any());
        verifyNoInteractions(transactionRepository);
    }

    @Test
    void transfer_whenHigherIdAccountIsMissing_throwsAccountNotFound_andSavesNothing() {
        when(accountRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(accountWithBalance("100.00")));
        when(accountRepository.findByIdForUpdate(2L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> transferService.transferAmount(request(1L, 2L, "10.00", "REF-N2")))
                .isInstanceOf(AccountNotFoundException.class)
                .hasMessageContaining("2");

        verify(accountRepository, never()).save(any());
        verifyNoInteractions(transactionRepository);
    }

    @Test
    void transfer_withInsufficientFunds_throws_andChangesNothing() {
        Account from = accountWithBalance("100.00");
        Account to = accountWithBalance("50.00");
        when(accountRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(from));
        when(accountRepository.findByIdForUpdate(2L)).thenReturn(Optional.of(to));

        assertThatThrownBy(() -> transferService.transferAmount(request(1L, 2L, "100.01", "REF-F1")))
                .isInstanceOf(InsufficientFundsException.class);

        assertThat(from.getBalance()).isEqualByComparingTo("100.00");
        assertThat(to.getBalance()).isEqualByComparingTo("50.00");
        verify(accountRepository, never()).save(any());
        // The service READS the transaction table (duplicate check) before it checks funds, so we can't
        // say "no interactions at all". We only require that nothing was WRITTEN.
        verify(transactionRepository, never()).save(any());
    }

    @Test
    void transfer_whenReferenceAlreadyUsedOnSenderAccount_throwsDuplicate_andChangesNothing() {
        Account from = accountWithBalance("100.00");
        Account to = accountWithBalance("50.00");
        when(accountRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(from));
        when(accountRepository.findByIdForUpdate(2L)).thenReturn(Optional.of(to));
        // The reference is already used on the sender account, but NOT by this transfer
        // (it is a plain CREDIT entry, not the debit half of an earlier transfer).
        when(transactionRepository.findByAccountIdAndReferenceId(1L, "REF-D1"))
                .thenReturn(Optional.of(entry(1L, TransactionType.CREDIT, "10.00", null, "REF-D1")));
        when(transactionRepository.findByAccountIdAndReferenceId(2L, "REF-D1")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> transferService.transferAmount(request(1L, 2L, "10.00", "REF-D1")))
                .isInstanceOf(DuplicateReferenceException.class);

        assertThat(from.getBalance()).isEqualByComparingTo("100.00");
        assertThat(to.getBalance()).isEqualByComparingTo("50.00");
        verify(accountRepository, never()).save(any());
        verify(transactionRepository, never()).save(any());
    }

    @Test
    void transfer_whenReferenceAlreadyUsedOnReceiverAccount_throwsDuplicate_andChangesNothing() {
        Account from = accountWithBalance("100.00");
        Account to = accountWithBalance("50.00");
        when(accountRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(from));
        when(accountRepository.findByIdForUpdate(2L)).thenReturn(Optional.of(to));
        // The service looks up the reference on both accounts. Mockito's strict mode wants every
        // call it will see to be stubbed once we stub one of them, so we say both explicitly.
        when(transactionRepository.findByAccountIdAndReferenceId(1L, "REF-D2")).thenReturn(Optional.empty());
        when(transactionRepository.findByAccountIdAndReferenceId(2L, "REF-D2"))
                .thenReturn(Optional.of(entry(2L, TransactionType.CREDIT, "10.00", null, "REF-D2")));

        assertThatThrownBy(() -> transferService.transferAmount(request(1L, 2L, "10.00", "REF-D2")))
                .isInstanceOf(DuplicateReferenceException.class);

        assertThat(from.getBalance()).isEqualByComparingTo("100.00");
        assertThat(to.getBalance()).isEqualByComparingTo("50.00");
        verify(accountRepository, never()).save(any());
        verify(transactionRepository, never()).save(any());
    }

    // ------------------------------------------------------- idempotent retry

    @Test
    void transfer_retryOfTheSameRequest_returnsOriginalResult_andMovesNoMoney() {
        // Balances AFTER the original transfer of 10.00 from account 1 to account 2.
        Account from = accountWithBalance("40.00");
        Account to = accountWithBalance("60.00");
        when(accountRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(from));
        when(accountRepository.findByIdForUpdate(2L)).thenReturn(Optional.of(to));
        // The two ledger entries the original transfer wrote:
        when(transactionRepository.findByAccountIdAndReferenceId(1L, "REF-R1"))
                .thenReturn(Optional.of(entry(1L, TransactionType.DEBIT, "10.00", "rent", "REF-R1")));
        when(transactionRepository.findByAccountIdAndReferenceId(2L, "REF-R1"))
                .thenReturn(Optional.of(entry(2L, TransactionType.CREDIT, "10.00", null, "REF-R1")));

        // The client sends exactly the same request again.
        TransferResponse response = transferService.transferAmount(request(1L, 2L, "10.00", "REF-R1"));

        assertThat(response.status()).isEqualTo("COMPLETED");
        assertThat(response.fromAccountId()).isEqualTo(1L);
        assertThat(response.toAccountId()).isEqualTo(2L);
        assertThat(response.amount()).isEqualByComparingTo("10.00");
        assertThat(response.referenceId()).isEqualTo("REF-R1");

        // No money moved and nothing was written.
        assertThat(from.getBalance()).isEqualByComparingTo("40.00");
        assertThat(to.getBalance()).isEqualByComparingTo("60.00");
        verify(accountRepository, never()).save(any());
        verify(transactionRepository, never()).save(any());
    }

    @Test
    void transfer_sameReferenceButDifferentAmount_throwsDuplicate_andChangesNothing() {
        Account from = accountWithBalance("40.00");
        Account to = accountWithBalance("60.00");
        when(accountRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(from));
        when(accountRepository.findByIdForUpdate(2L)).thenReturn(Optional.of(to));
        // The original transfer was for 10.00 ...
        when(transactionRepository.findByAccountIdAndReferenceId(1L, "REF-R2"))
                .thenReturn(Optional.of(entry(1L, TransactionType.DEBIT, "10.00", "rent", "REF-R2")));
        when(transactionRepository.findByAccountIdAndReferenceId(2L, "REF-R2"))
                .thenReturn(Optional.of(entry(2L, TransactionType.CREDIT, "10.00", null, "REF-R2")));

        // ... but this request, with the same reference, asks for 20.00.
        assertThatThrownBy(() -> transferService.transferAmount(request(1L, 2L, "20.00", "REF-R2")))
                .isInstanceOf(DuplicateReferenceException.class);

        assertThat(from.getBalance()).isEqualByComparingTo("40.00");
        assertThat(to.getBalance()).isEqualByComparingTo("60.00");
        verify(accountRepository, never()).save(any());
        verify(transactionRepository, never()).save(any());
    }
}