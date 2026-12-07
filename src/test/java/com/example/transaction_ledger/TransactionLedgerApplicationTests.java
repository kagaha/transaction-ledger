package com.example.transaction_ledger;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.transaction_ledger.entity.Account;
import com.example.transaction_ledger.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;

class TransactionLedgerApplicationTests extends AbstractIntegrationTest {

	@Test
	void contextLoads() {
		// Passing means: the app started, Flyway ran your migration on real MySQL,
		// and Hibernate's schema validation accepted your entities.
	}

	@Test
	void canSaveAndReadAnAccountOnRealMySql() {
		Account saved = accountRepository.save(new Account("Test"));

		assertThat(accountRepository.findById(saved.getId())).isPresent();
		assertThat(saved.getBalance()).isEqualByComparingTo("0");
	}
}