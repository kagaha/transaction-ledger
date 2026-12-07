package com.example.transaction_ledger.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.transaction_ledger.dto.request.TransferRequest;
import com.example.transaction_ledger.dto.response.TransferResponse;
import com.example.transaction_ledger.exception.AccountNotFoundException;
import com.example.transaction_ledger.exception.DuplicateReferenceException;
import com.example.transaction_ledger.exception.InsufficientFundsException;
import com.example.transaction_ledger.service.TransferService;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * CONTROLLER TEST for TransferController (POST /api/v1/transfer).
 * Web layer only: the TransferService is a mock.
 */
@WebMvcTest(TransferController.class)
class TransferControllerTest {

    @Autowired
    MockMvc mockMvc;

    @MockitoBean
    TransferService transferService;

    private static final String URL = "/api/v1/transfer";

    private static final String VALID_BODY =
            "{\"fromAccountId\":1,\"toAccountId\":2,\"amount\":50.00,\"referenceId\":\"REF-T1\",\"description\":\"rent\"}";

    @Test
    void transfer_withValidBody_returns201AndCompletedStatus() throws Exception {
        when(transferService.transferAmount(any(TransferRequest.class)))
                .thenReturn(new TransferResponse(
                        1L, 2L, new BigDecimal("50.00"), "REF-T1", "COMPLETED", "Transfer completed successfully"));

        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.fromAccountId").value(1))
                .andExpect(jsonPath("$.toAccountId").value(2))
                .andExpect(jsonPath("$.amount").value(50.0))
                .andExpect(jsonPath("$.referenceId").value("REF-T1"))
                .andExpect(jsonPath("$.status").value("COMPLETED"));
    }

    @Test
    void transfer_withMissingDestination_returns400_andServiceNotCalled() throws Exception {
        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromAccountId\":1,\"amount\":50.00,\"referenceId\":\"REF-T1\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Destination account ID is required"));

        verifyNoInteractions(transferService);
    }

    @Test
    void transfer_withZeroAmount_returns400() throws Exception {
        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromAccountId\":1,\"toAccountId\":2,\"amount\":0,\"referenceId\":\"REF-T1\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Transfer amount must be greater than zero"));
    }

    @Test
    void transfer_withNegativeAmount_returns400() throws Exception {
        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromAccountId\":1,\"toAccountId\":2,\"amount\":-10,\"referenceId\":\"REF-T1\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void transfer_withMissingReferenceId_returns400() throws Exception {
        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromAccountId\":1,\"toAccountId\":2,\"amount\":50.00}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Reference Id is required"));
    }

    @Test
    void transfer_withReferenceIdLongerThan100_returns400() throws Exception {
        String longRef = "r".repeat(101);

        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromAccountId\":1,\"toAccountId\":2,\"amount\":50.00,\"referenceId\":\""
                                + longRef + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Reference ID cannot exceed 100 characters"));
    }

    @Test
    void transfer_withMalformedJson_returns400() throws Exception {
        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not json"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void transfer_toTheSameAccount_returns400() throws Exception {
        when(transferService.transferAmount(any(TransferRequest.class)))
                .thenThrow(new IllegalArgumentException("Source and destination accounts must be different."));

        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromAccountId\":1,\"toAccountId\":1,\"amount\":50.00,\"referenceId\":\"REF-T1\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Source and destination accounts must be different."));
    }

    @Test
    void transfer_withInsufficientFunds_returns422() throws Exception {
        when(transferService.transferAmount(any(TransferRequest.class)))
                .thenThrow(new InsufficientFundsException(new BigDecimal("10.00"), new BigDecimal("50.00")));

        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BODY))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.status").value(422));
    }

    @Test
    void transfer_withDuplicateReference_returns409() throws Exception {
        when(transferService.transferAmount(any(TransferRequest.class)))
                .thenThrow(new DuplicateReferenceException("REF-T1"));

        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BODY))
                .andExpect(status().isConflict());
    }

    @Test
    void transfer_whenAnAccountIsMissing_returns404() throws Exception {
        when(transferService.transferAmount(any(TransferRequest.class)))
                .thenThrow(new AccountNotFoundException(2L));

        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BODY))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Account not found with ID: 2"));
    }

    @Test
    void transfer_withMoreThanTwoDecimals_returns400() throws Exception {
        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromAccountId\":1,\"toAccountId\":2,\"amount\":10.123,\"referenceId\":\"REF-T1\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message")
                        .value("Transfer amount must have at most 17 integer digits and 2 decimal places"));
    }

    @Test
    void transfer_withDescriptionLongerThan255_returns400() throws Exception {
        String longDescription = "d".repeat(256);
        mockMvc.perform(post(URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromAccountId\":1,\"toAccountId\":2,\"amount\":10.00,\"referenceId\":\"REF-T1\",\"description\":\""
                                + longDescription + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Description cannot exceed 255 characters"));
    }
}
