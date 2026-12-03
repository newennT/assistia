package com.assistia.dto.diagnostic;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record DiagnosticRequest(
        @NotNull @Positive Long ticketId,
        @Size(max = 2000) String question) {
}
