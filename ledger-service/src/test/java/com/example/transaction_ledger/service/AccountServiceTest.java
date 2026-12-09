package com.example.transaction_ledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.transaction_ledger.entity.Account;
import com.example.transaction_ledger.exception.AccountNotFoundException;
import com.example.transaction_ledger.repository.AccountRepository;
import java.math.BigDecimal;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * UNIT TEST for AccountService.
 *
 * HOW THIS WORKS (for beginners):
 *  - We never touch a real database. AccountRepository is replaced by a "mock" (a fake).
 *  - @Mock          -> creates the fake repository.
 *  - @InjectMocks   -> creates a REAL AccountService and hands it the fake repository.
 *  - Each @Test follows 3 steps:  Arrange (set up) -> Act (call the method) -> Assert (check result).
 */
@ExtendWith(MockitoExtension.class)
class AccountServiceTest {

    @Mock
    AccountRepository accountRepository;

    @InjectMocks
    AccountService accountService;

    // ---------------------------------------------------------------- createAccount

    @Test
    void createAccount_trimsName_andSavesAccountWithZeroBalance() {
        // Arrange: when save() is called, just return whatever it was given (like a real repository would)
        when(accountRepository.save(any(Account.class))).thenAnswer(inv -> inv.getArgument(0));

        // Act: note the extra spaces around the name
        Account result = accountService.createAccount("  Savings  ");

        // Assert: the object that was passed to save() had a trimmed name and a zero balance
        ArgumentCaptor<Account> captor = ArgumentCaptor.forClass(Account.class); // "captures" what was passed in
        verify(accountRepository).save(captor.capture());
        Account saved = captor.getValue();

        assertThat(saved.getName()).isEqualTo("Savings");
        assertThat(saved.getBalance()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(result).isSameAs(saved);
    }

    @Test
    void createAccount_withNullName_throwsIllegalArgument_andSavesNothing() {
        assertThatThrownBy(() -> accountService.createAccount(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Account name is required");

        verifyNoInteractions(accountRepository); // nothing should have touched the repository
    }

    @Test
    void createAccount_withBlankName_throwsIllegalArgument_andSavesNothing() {
        assertThatThrownBy(() -> accountService.createAccount("   "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Account name is required");

        verifyNoInteractions(accountRepository);
    }

    // ------------------------------------------------------------------- getAccount

    @Test
    void getAccount_whenExists_returnsIt() {
        Account account = new Account("Savings");
        when(accountRepository.findById(1L)).thenReturn(Optional.of(account));

        Account result = accountService.getAccount(1L);

        assertThat(result).isSameAs(account);
    }

    @Test
    void getAccount_whenMissing_throwsAccountNotFound() {
        when(accountRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> accountService.getAccount(99L))
                .isInstanceOf(AccountNotFoundException.class)
                .hasMessageContaining("99");
    }

    // ------------------------------------------------------------------- getBalance

    @Test
    void getBalance_returnsTheAccountsBalance() {
        Account account = new Account("Savings");
        account.setBalance(new BigDecimal("250.75"));
        when(accountRepository.findById(1L)).thenReturn(Optional.of(account));

        BigDecimal balance = accountService.getBalance(1L);

        assertThat(balance).isEqualByComparingTo("250.75");
    }

    @Test
    void getBalance_whenAccountMissing_throwsAccountNotFound() {
        when(accountRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> accountService.getBalance(99L))
                .isInstanceOf(AccountNotFoundException.class);
    }
}
