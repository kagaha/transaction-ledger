package com.example.transaction_ledger.dto.request;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

public record TransferRequest(

        @NotNull(message = "Source account ID is required")
        Long fromAccountId,

        @NotNull(message = "Destination account ID is required")
        Long toAccountId,

        @NotNull(message = "Transfer amount is required")
        @DecimalMin(value = "0.00", inclusive = false, message = "Transfer amount must be greater than zero")
        @Digits(integer = 17, fraction = 2,
                message = "Transfer amount must have at most 17 integer digits and 2 decimal places")
        BigDecimal amount,

        @NotNull(message = "Reference Id is required")
        @Size(max = 100, message = "Reference ID cannot exceed 100 characters")
        String referenceId,

        @Size(max = 255, message = "Description cannot exceed 255 characters")
        String description
) {
}
