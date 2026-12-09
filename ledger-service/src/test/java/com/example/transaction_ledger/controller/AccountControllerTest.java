package com.example.transaction_ledger.controller;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.transaction_ledger.entity.Account;
import com.example.transaction_ledger.exception.AccountNotFoundException;
import com.example.transaction_ledger.service.AccountService;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * CONTROLLER TEST for AccountController.
 *
 * @WebMvcTest starts ONLY the web layer (controllers, validation, JSON, and GlobalExceptionHandler).
 * There is no database. The service is replaced by a mock (@MockitoBean).
 * MockMvc lets us "send HTTP requests" to the controller without starting a real server.
 *
 * NOTE: Spring Boot 4 moved @WebMvcTest to the package imported above. If your IDE shows it in red,
 * press Alt+Enter on it and import the suggested WebMvcTest.
 */
@WebMvcTest(AccountController.class)
class AccountControllerTest {

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    AccountService accountService;

    // ------------------------------------------------------------ POST /api/v1/accounts

    @Test
    void createAccount_withValidBody_returns201AndTheAccount() throws Exception {
        when(accountService.createAccount("Savings")).thenReturn(new Account("Savings"));

        mockMvc.perform(post("/api/v1/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Savings\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("Savings"));
    }

    @Test
    void createAccount_withBlankName_returns400_andServiceIsNotCalled() throws Exception {
        mockMvc.perform(post("/api/v1/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value("Account name cannot be blank."));

        verifyNoInteractions(accountService);
    }

    @Test
    void createAccount_withNameLongerThan100Chars_returns400() throws Exception {
        String longName = "a".repeat(101);

        mockMvc.perform(post("/api/v1/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + longName + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Account name cannot exceed 100 characters."));
    }

    @Test
    void createAccount_withMalformedJson_returns400() throws Exception {
        mockMvc.perform(post("/api/v1/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{this is not json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message")
                        .value("Invalid request body. Please check the supplied field values."));
    }

    // ------------------------------------------------------- GET /api/v1/accounts/{id}

    @Test
    void getAccount_whenExists_returns200() throws Exception {
        when(accountService.getAccount(1L)).thenReturn(new Account("Savings"));

        mockMvc.perform(get("/api/v1/accounts/1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Savings"));
    }

    @Test
    void getAccount_whenMissing_returns404WithMessage() throws Exception {
        when(accountService.getAccount(99L)).thenThrow(new AccountNotFoundException(99L));

        mockMvc.perform(get("/api/v1/accounts/99"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.message").value("Account not found with ID: 99"));
    }

    @Test
    void getAccount_withNonNumericId_returns400() throws Exception {
        mockMvc.perform(get("/api/v1/accounts/abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Invalid value provided for parameter 'accountId'."));
    }

    // ------------------------------------------------ GET /api/v1/accounts/{id}/balance

    @Test
    void getBalance_returns200WithBalance() throws Exception {
        when(accountService.getBalance(1L)).thenReturn(new BigDecimal("150.00"));

        mockMvc.perform(get("/api/v1/accounts/1/balance"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountId").value(1))
                .andExpect(jsonPath("$.balance").value(150.0));
    }

    @Test
    void getBalance_whenAccountMissing_returns404() throws Exception {
        when(accountService.getBalance(99L)).thenThrow(new AccountNotFoundException(99L));

        mockMvc.perform(get("/api/v1/accounts/99/balance"))
                .andExpect(status().isNotFound());
    }
}
