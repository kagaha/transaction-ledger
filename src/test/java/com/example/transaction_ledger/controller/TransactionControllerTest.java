package com.example.transaction_ledger.controller;

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.transaction_ledger.entity.LedgerTransactions;
import com.example.transaction_ledger.entity.TransactionType;
import com.example.transaction_ledger.exception.AccountNotFoundException;
import com.example.transaction_ledger.exception.DuplicateReferenceException;
import com.example.transaction_ledger.exception.InsufficientFundsException;
import com.example.transaction_ledger.service.AccountService;
import com.example.transaction_ledger.service.TransactionService;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * CONTROLLER TEST for TransactionController (create transaction + transaction history).
 * Web layer only: no database, services are mocks. See AccountControllerTest for the basics.
 */
@WebMvcTest(TransactionController.class)
class TransactionControllerTest {

    @Autowired
    MockMvc mockMvc;

    // TransactionController's constructor needs BOTH services, so both must be mocked.
    @MockitoBean
    TransactionService transactionService;

    @MockitoBean
    AccountService accountService;

    private static final String URL = "/api/v1/accounts/1/transactions";

    private static final String VALID_CREDIT_BODY =
            "{\"type\":\"CREDIT\",\"amount\":50.00,\"description\":\"salary\",\"referenceId\":\"REF-1\"}";

    // ----------------------------------------------------------------- POST create

    @Test
    void createTransaction_withValidBody_returns201() throws Exception {
        LedgerTransactions saved = new LedgerTransactions(
                1L, TransactionType.CREDIT, new BigDecimal("50.00"), "salary", "REF-1", new BigDecimal("150.00"));

        // argThat + compareTo: compares BigDecimal by value, so 50.00 and 50.0 both match
        when(transactionService.createTransaction(
                eq(1L),
                eq(TransactionType.CREDIT),
                argThat(a -> a.compareTo(new BigDecimal("50.00")) == 0),
                eq("salary"),
                eq("REF-1")))
                .thenReturn(saved);

        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_CREDIT_BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.accountId").value(1))
                .andExpect(jsonPath("$.type").value("CREDIT"))
                .andExpect(jsonPath("$.referenceId").value("REF-1"))
                .andExpect(jsonPath("$.balanceAfterTransaction").value(150.0));
    }

    @Test
    void createTransaction_withZeroAmount_returns400_andServiceNotCalled() throws Exception {
        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"CREDIT\",\"amount\":0,\"referenceId\":\"REF-1\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Amount must be greater than zero"));

        verifyNoInteractions(transactionService);
    }

    @Test
    void createTransaction_withNegativeAmount_returns400() throws Exception {
        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"DEBIT\",\"amount\":-5.00,\"referenceId\":\"REF-1\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Amount must be greater than zero"));
    }

    @Test
    void createTransaction_withMoreThanTwoDecimals_returns400() throws Exception {
        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"CREDIT\",\"amount\":10.123,\"referenceId\":\"REF-1\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createTransaction_withMissingReferenceId_returns400() throws Exception {
        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"CREDIT\",\"amount\":10.00}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Reference ID is required"));
    }

    @Test
    void createTransaction_withMissingType_returns400() throws Exception {
        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":10.00,\"referenceId\":\"REF-1\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Transaction type is required"));
    }

    @Test
    void createTransaction_withUnknownType_returns400() throws Exception {
        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"TRANSFER\",\"amount\":10.00,\"referenceId\":\"REF-1\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void createTransaction_whenInsufficientFunds_returns422() throws Exception {
        when(transactionService.createTransaction(eq(1L), eq(TransactionType.CREDIT), argThat(a -> true), eq("salary"), eq("REF-1")))
                .thenThrow(new InsufficientFundsException(new BigDecimal("10.00"), new BigDecimal("50.00")));

        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_CREDIT_BODY))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.status").value(422));
    }

    @Test
    void createTransaction_whenDuplicateReference_returns409() throws Exception {
        when(transactionService.createTransaction(eq(1L), eq(TransactionType.CREDIT), argThat(a -> true), eq("salary"), eq("REF-1")))
                .thenThrow(new DuplicateReferenceException("REF-1"));

        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_CREDIT_BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Reference ID already exists: REF-1"));
    }

    @Test
    void createTransaction_whenAccountMissing_returns404() throws Exception {
        when(transactionService.createTransaction(eq(1L), eq(TransactionType.CREDIT), argThat(a -> true), eq("salary"), eq("REF-1")))
                .thenThrow(new AccountNotFoundException(1L));

        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_CREDIT_BODY))
                .andExpect(status().isNotFound());
    }

    // ----------------------------------------------------------------- GET history

    @Test
    void getHistory_usesDefaults_andReturnsPaginationMetadata() throws Exception {
        LedgerTransactions tx = new LedgerTransactions(
                1L, TransactionType.CREDIT, new BigDecimal("50.00"), "salary", "REF-1", new BigDecimal("150.00"));
        when(transactionService.getTransactions(eq(1L), isNull(), eq(0), eq(10)))
                .thenReturn(new PageImpl<>(List.of(tx), PageRequest.of(0, 10), 1));

        mockMvc.perform(get(URL))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountId").value(1))
                .andExpect(jsonPath("$.transactions.length()").value(1))
                .andExpect(jsonPath("$.transactions[0].referenceId").value("REF-1"))
                .andExpect(jsonPath("$.pagination.page").value(0))
                .andExpect(jsonPath("$.pagination.pageSize").value(10))
                .andExpect(jsonPath("$.pagination.totalElements").value(1))
                .andExpect(jsonPath("$.pagination.hasNext").value(false));
    }

    @Test
    void getHistory_withTypeFilter_passesTypeToService() throws Exception {
        when(transactionService.getTransactions(eq(1L), eq(TransactionType.DEBIT), eq(0), eq(10)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(0, 10), 0));

        mockMvc.perform(get(URL).param("type", "DEBIT"))
                .andExpect(status().isOk());

        verify(transactionService).getTransactions(1L, TransactionType.DEBIT, 0, 10);
    }

    @Test
    void getHistory_withPageAndPageSize_passesThemToService() throws Exception {
        when(transactionService.getTransactions(eq(1L), isNull(), eq(2), eq(25)))
                .thenReturn(new PageImpl<>(List.of(), PageRequest.of(2, 25), 0));

        mockMvc.perform(get(URL).param("page", "2").param("pageSize", "25"))
                .andExpect(status().isOk());

        verify(transactionService).getTransactions(1L, null, 2, 25);
    }

    @Test
    void getHistory_withInvalidType_returns400WithHelpfulMessage() throws Exception {
        mockMvc.perform(get(URL).param("type", "BANANA"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message")
                        .value("Invalid transaction type. Allowed values are CREDIT and DEBIT."));
    }

    @Test
    void getHistory_withNegativePage_returns400() throws Exception {
        mockMvc.perform(get(URL).param("page", "-1"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void getHistory_withPageSizeZero_returns400() throws Exception {
        mockMvc.perform(get(URL).param("pageSize", "0"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void getHistory_withPageSizeOver100_returns400() throws Exception {
        mockMvc.perform(get(URL).param("pageSize", "101"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void getHistory_whenAccountMissing_returns404() throws Exception {
        when(transactionService.getTransactions(eq(1L), isNull(), eq(0), eq(10)))
                .thenThrow(new AccountNotFoundException(1L));

        mockMvc.perform(get(URL))
                .andExpect(status().isNotFound());
    }
}
