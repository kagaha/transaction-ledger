package com.example.transaction_ledger.support;

import com.example.transaction_ledger.repository.AccountRepository;
import com.example.transaction_ledger.repository.OutboxEventRepository;
import com.example.transaction_ledger.repository.TransactionRepository;
import com.example.transaction_ledger.service.OutboxService;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.mysql.MySQLContainer;

// DB_PASSWORD only needs to RESOLVE: the real connection details come from the container.
// outbox.publisher.enabled=false stops the background publisher from running during tests.
@SpringBootTest(properties = {
        "DB_PASSWORD=unused",
        "outbox.publisher.enabled=false"
})
public abstract class AbstractIntegrationTest {

    // ONE MySQL container for the whole test run, shared by every integration test class.
    // It is started once below and is removed automatically when the test JVM exits.
    // (@ServiceConnection points the app's datasource at it; Flyway runs your real migrations.)
    @ServiceConnection
    static final MySQLContainer mysql = new MySQLContainer("mysql:8.4");

    static {
        mysql.start();
    }

    @Autowired
    protected AccountRepository accountRepository;

    @Autowired
    protected TransactionRepository transactionRepository;

    @Autowired
    protected OutboxEventRepository outboxEventRepository;

    // Every test starts with empty tables, so tests can't affect each other.
    @BeforeEach
    void cleanDatabase() {
        outboxEventRepository.deleteAll();
        transactionRepository.deleteAll();   // child table first (foreign key)
        accountRepository.deleteAll();
    }
}