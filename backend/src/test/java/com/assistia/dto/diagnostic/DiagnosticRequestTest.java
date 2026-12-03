package com.assistia.dto.diagnostic;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DiagnosticRequestTest {
    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    void acceptsPositiveTicketIdAndOptionalQuestion() {
        assertThat(validator.validate(new DiagnosticRequest(42L, null))).isEmpty();
        assertThat(validator.validate(new DiagnosticRequest(42L, "VPN indisponible"))).isEmpty();
    }

    @Test
    void rejectsMissingOrNonPositiveTicketIdAndOversizedQuestion() {
        assertThat(validator.validate(new DiagnosticRequest(null, null))).isNotEmpty();
        assertThat(validator.validate(new DiagnosticRequest(0L, null))).isNotEmpty();
        assertThat(validator.validate(new DiagnosticRequest(42L, "x".repeat(2001)))).isNotEmpty();
    }
}
