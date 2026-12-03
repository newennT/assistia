package com.assistia.controller;

import com.assistia.dto.knowledge.KnowledgeDocumentAnswerResponse;
import com.assistia.dto.knowledge.KnowledgeDocumentAnswerSource;
import com.assistia.service.KnowledgeDocumentAnswerService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(KnowledgeDocumentAnswerController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import(ApiExceptionHandler.class)
class KnowledgeDocumentAnswerControllerTest {
    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private KnowledgeDocumentAnswerService answerService;

    @Test
    void returnsAnswerAndValidatedSourceMetadata() throws Exception {
        when(answerService.answer("Pourquoi le VPN échoue ?")).thenReturn(new KnowledgeDocumentAnswerResponse(
                "Vérifiez le client VPN.", true, List.of(),
                List.of(new KnowledgeDocumentAnswerSource(7, "Guide VPN", 3, 61, 2, 4, 0.125))));

        mockMvc.perform(post("/api/knowledge-documents/answer")
                        .contentType(APPLICATION_JSON)
                        .content("{\"question\":\"Pourquoi le VPN échoue ?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("Vérifiez le client VPN."))
                .andExpect(jsonPath("$.isSufficient").value(true))
                .andExpect(jsonPath("$.sources[0].documentId").value(7))
                .andExpect(jsonPath("$.sources[0].documentVersion").value(3))
                .andExpect(jsonPath("$.sources[0].chunkId").value(61))
                .andExpect(jsonPath("$.sources[0].cosineDistance").value(0.125))
                .andExpect(jsonPath("$.sources[0].content").doesNotExist());
        verify(answerService).answer("Pourquoi le VPN échoue ?");
    }

    @Test
    void rejectsBlankQuestionAtTheRestBoundary() throws Exception {
        mockMvc.perform(post("/api/knowledge-documents/answer")
                        .contentType(APPLICATION_JSON)
                        .content("{\"question\":\"  \"}"))
                .andExpect(status().isBadRequest());
    }
}
