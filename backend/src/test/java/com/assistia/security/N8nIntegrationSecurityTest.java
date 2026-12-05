package com.assistia.security;

import com.assistia.entity.Ticket;
import com.assistia.entity.TicketCategory;
import com.assistia.entity.TicketPriority;
import com.assistia.entity.TicketStatus;
import com.assistia.entity.User;
import com.assistia.entity.UserRole;
import com.assistia.repository.AIAnalysisRepository;
import com.assistia.repository.TicketRepository;
import com.assistia.repository.UserRepository;
import com.assistia.service.GeminiAnalysisProvider;
import com.assistia.service.SqlServerApplicationLockException;
import com.assistia.service.SqlServerIdempotencyLock;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "assistia.integration.api-key=test-n8n-secret")
@AutoConfigureMockMvc
class N8nIntegrationSecurityTest {
    private static final String API_KEY_HEADER = "X-AssistIA-Integration-Key";
    private static final String API_KEY = "test-n8n-secret";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private AIAnalysisRepository analysisRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @MockitoBean
    private GeminiAnalysisProvider geminiAnalysisProvider;

    @MockitoBean
    private SqlServerIdempotencyLock idempotencyLock;

    private Long ticketId;

    @BeforeEach
    void setUp() {
        analysisRepository.deleteAll();
        ticketRepository.deleteAll();
        userRepository.deleteAll();
        User creator = userRepository.saveAndFlush(new User(
                "n8n-" + UUID.randomUUID() + "@assistia.local",
                "N8n",
                "Test",
                UserRole.USER,
                "IT"));
        creator.setPasswordHash(passwordEncoder.encode("correct-horse-battery"));
        creator = userRepository.saveAndFlush(creator);
        Ticket ticket = ticketRepository.saveAndFlush(new Ticket(
                "VPN indisponible",
                "La connexion VPN échoue après le mot de passe.",
                TicketStatus.OPEN,
                TicketPriority.MEDIUM,
                TicketCategory.VPN,
                creator,
                null));
        ticketId = ticket.getId();
        doAnswer(invocation -> {
            Supplier<?> operation = invocation.getArgument(2);
            return operation.get();
        }).when(idempotencyLock).withLock(anyLong(), anyString(), any());
    }

    @Test
    void rejectsMissingAndIncorrectIntegrationSecrets() throws Exception {
        mockMvc.perform(post("/api/integration/tickets/{ticketId}/analyses", ticketId)
                        .header("Idempotency-Key", "n8n-ticket-1")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(post("/api/integration/tickets/{ticketId}/analyses", ticketId)
                        .header(API_KEY_HEADER, "incorrect")
                        .header("Idempotency-Key", "n8n-ticket-1")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void integrationCannotUseHumanSensitiveEndpointsOrTechnicianRoutes() throws Exception {
        mockMvc.perform(patch("/api/tickets/{ticketId}/status", ticketId)
                        .header(API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"IN_PROGRESS\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/diagnostics")
                        .header(API_KEY_HEADER, API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ticketId\":" + ticketId + ",\"question\":\"Diagnostiquer\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void reportsAnExplicitConflictWhenTheIdempotencyLockIsBusy() throws Exception {
        org.mockito.Mockito.reset(idempotencyLock);
        org.mockito.Mockito.when(idempotencyLock.withLock(
                        org.mockito.ArgumentMatchers.eq(ticketId),
                        org.mockito.ArgumentMatchers.eq("busy-key"),
                        any()))
                .thenThrow(new SqlServerApplicationLockException(-1));

        mockMvc.perform(post("/api/integration/tickets/{ticketId}/analyses", ticketId)
                        .header(API_KEY_HEADER, API_KEY)
                        .header("Idempotency-Key", "busy-key"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ANALYSIS_IN_PROGRESS"));
    }

    @Test
    void createsAndRetrievesAnalysisAndReusesIdempotencyKey() throws Exception {
        when(geminiAnalysisProvider.generate(any(), any(), any())).thenReturn(validAnalysisJson());

        MvcResult created = mockMvc.perform(post("/api/integration/tickets/{ticketId}/analyses", ticketId)
                        .header(API_KEY_HEADER, API_KEY)
                        .header("Idempotency-Key", "n8n-ticket-42")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ticketId").value(ticketId))
                .andExpect(jsonPath("$.suggestedCategory").value("VPN"))
                .andExpect(jsonPath("$.suggestedPriority").value("HIGH"))
                .andExpect(jsonPath("$.modelUsed").value("gemini-3.6-flash"))
                .andReturn();

        long analysisId = new ObjectMapper()
                .readTree(created.getResponse().getContentAsString())
                .get("id").asLong();

        mockMvc.perform(post("/api/integration/tickets/{ticketId}/analyses", ticketId)
                        .header(API_KEY_HEADER, API_KEY)
                        .header("Idempotency-Key", "n8n-ticket-42")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(analysisId));

        mockMvc.perform(get("/api/integration/tickets/{ticketId}/analyses/{analysisId}",
                        ticketId, analysisId)
                        .header(API_KEY_HEADER, API_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ticketId").value(ticketId));

        verify(geminiAnalysisProvider, times(1)).generate(any(), any(), any());
    }

    @Test
    void distinguishesUnknownTicketAndUnknownAnalysis() throws Exception {
        mockMvc.perform(post("/api/integration/tickets/999999/analyses")
                        .header(API_KEY_HEADER, API_KEY)
                        .header("Idempotency-Key", "n8n-missing-ticket"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Ticket introuvable : 999999"));

        mockMvc.perform(get("/api/integration/tickets/{ticketId}/analyses/999999", ticketId)
                        .header(API_KEY_HEADER, API_KEY))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.message").value("Analyse introuvable : 999999"));
    }

    private String validAnalysisJson() {
        return """
                {
                  "summary":"La connexion VPN échoue après le mot de passe.",
                  "suggestedCategory":"VPN",
                  "suggestedPriority":"HIGH",
                  "possibleCauses":["Erreur MFA ou VPN"],
                  "suggestedActions":["Vérifier l'étape MFA"],
                  "confidence":0.75
                }
                """;
    }
}
