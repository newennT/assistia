package com.assistia.controller;

import com.assistia.dto.diagnostic.DiagnosticRequest;
import com.assistia.dto.diagnostic.DiagnosticResponse;
import com.assistia.dto.diagnostic.DiagnosticResponse.DiagnosticSource;
import com.assistia.dto.diagnostic.DiagnosticResponse.DiagnosticStep;
import com.assistia.dto.diagnostic.DiagnosticResponse.KnownFact;
import com.assistia.dto.diagnostic.DiagnosticResponse.SourceType;
import com.assistia.entity.TicketCategory;
import com.assistia.entity.TicketStatus;
import com.assistia.entity.User;
import com.assistia.entity.UserRole;
import com.assistia.security.AssistiaPrincipal;
import com.assistia.service.DiagnosticOrchestrationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(DiagnosticController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import(ApiExceptionHandler.class)
class DiagnosticControllerTest {
    @Autowired MockMvc mockMvc;
    @MockitoBean DiagnosticOrchestrationService diagnosticService;

    @Test
    void acceptsDiagnosticRequestAndReturnsStructuredSources() throws Exception {
        when(diagnosticService.diagnose(42L, "VPN error", 12L, UserRole.TECHNICIAN))
                .thenReturn(response());

        mockMvc.perform(asTechnician(post("/api/diagnostics")
                        .contentType(APPLICATION_JSON)
                        .content("""
                                {"ticketId":42,"question":"VPN error"}
                                """)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ticketId").value(42))
                .andExpect(jsonPath("$.category").value("VPN"))
                .andExpect(jsonPath("$.technicalChecksPerformed").value(false))
                .andExpect(jsonPath("$.knownFacts[0].sourceIds[0]").value("ticket:42"))
                .andExpect(jsonPath("$.sources[0].type").value("CURRENT_TICKET"))
                .andExpect(jsonPath("$.sources[0].ticketId").value(42));
    }

    @Test
    void rejectsInvalidTicketIdAndOversizedQuestion() throws Exception {
        mockMvc.perform(asTechnician(post("/api/diagnostics")
                        .contentType(APPLICATION_JSON)
                        .content("{\"ticketId\":0}")))
                .andExpect(status().isBadRequest());
        mockMvc.perform(asTechnician(post("/api/diagnostics")
                        .contentType(APPLICATION_JSON)
                        .content("{\"ticketId\":42,\"question\":\"" + "x".repeat(2001) + "\"}")))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(diagnosticService);
    }

    private DiagnosticResponse response() {
        return new DiagnosticResponse(
                42L,
                TicketCategory.VPN,
                "VPN connection fails.",
                List.of(new KnownFact("The ticket reports a VPN failure.", List.of("ticket:42"))),
                List.of(),
                List.of(new DiagnosticStep(
                        1, "Collect the error", "Obtain the complete VPN error.", "The error is recorded.",
                        "The message narrows the next step.", "Share it with the technician.", List.of("ticket:42"))),
                List.of("Exact error message"),
                List.of(),
                false,
                List.of("No system check has been executed."),
                List.of(new DiagnosticSource(
                        "ticket:42", SourceType.CURRENT_TICKET, "VPN error",
                        42L, TicketStatus.OPEN, null, null, null, null, null, null)));
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder asTechnician(
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request) {
        User user = mock(User.class);
        when(user.getId()).thenReturn(12L);
        when(user.getEmail()).thenReturn("tech@assistia.local");
        when(user.getPasswordHash()).thenReturn("unused");
        when(user.getRole()).thenReturn(UserRole.TECHNICIAN);
        AssistiaPrincipal principal = new AssistiaPrincipal(user);
        return request.principal(UsernamePasswordAuthenticationToken.authenticated(
                principal, null, principal.getAuthorities()));
    }
}
