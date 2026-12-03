package com.assistia.dto.diagnostic;

import com.assistia.dto.diagnostic.DiagnosticResponse.DiagnosticSource;
import com.assistia.dto.diagnostic.DiagnosticResponse.DiagnosticStep;
import com.assistia.dto.diagnostic.DiagnosticResponse.Evidence;
import com.assistia.dto.diagnostic.DiagnosticResponse.KnownFact;
import com.assistia.dto.diagnostic.DiagnosticResponse.PossibleCause;
import com.assistia.dto.diagnostic.DiagnosticResponse.SourceType;
import com.assistia.dto.diagnostic.DiagnosticResponse.SupportLevel;
import com.assistia.entity.TicketCategory;
import com.assistia.entity.TicketStatus;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DiagnosticResponseTest {
    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    @Test
    void acceptsACompleteResponseWithBackendSourceReferences() {
        DiagnosticResponse response = new DiagnosticResponse(
                42L,
                TicketCategory.VPN,
                "Internet accessible, VPN connection fails.",
                List.of(new KnownFact("Internet works.", List.of("ticket:42"))),
                List.of(new PossibleCause(
                        "DNS resolution may fail.",
                        SupportLevel.POSSIBLE,
                        List.of(new Evidence("The VPN host lookup is not documented.", List.of("document:9:chunk:3"))))),
                List.of(new DiagnosticStep(
                        1, "Check DNS", "Resolve the VPN host.", "An IP address is returned.",
                        "No answer suggests a DNS issue.", "Collect the resolver output.", List.of("document:9:chunk:3"))),
                List.of("Exact VPN error"),
                List.of(),
                false,
                List.of("No checks have been executed on the user's device or server."),
                List.of(
                        new DiagnosticSource(
                                "ticket:42", SourceType.CURRENT_TICKET, "VPN unavailable",
                                42L, TicketStatus.OPEN, null, null, null, null, null, null),
                        new DiagnosticSource(
                                "document:9:chunk:3", SourceType.DOCUMENTATION, "VPN guide",
                                null, null, 9L, 2, 1003L, 3, 4, 0.12)));

        assertThat(validator.validate(response)).isEmpty();
    }

    @Test
    void rejectsFactsAndEvidenceWithoutSourceReferences() {
        DiagnosticResponse response = new DiagnosticResponse(
                42L,
                TicketCategory.VPN,
                "VPN issue.",
                List.of(new KnownFact("The VPN fails.", List.of())),
                List.of(new PossibleCause(
                        "Possible DNS issue.",
                        SupportLevel.POSSIBLE,
                        List.of(new Evidence("The symptom could fit DNS.", List.of())))),
                List.of(),
                List.of(),
                List.of(),
                false,
                List.of("No system checks have been executed."),
                List.of());

        assertThat(validator.validate(response)).isNotEmpty();
    }
}
