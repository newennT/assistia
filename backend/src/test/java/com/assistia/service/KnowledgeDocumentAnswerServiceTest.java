package com.assistia.service;

import com.assistia.dto.knowledge.KnowledgeDocumentAnswerResponse;
import com.assistia.dto.knowledge.KnowledgeDocumentSearchResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KnowledgeDocumentAnswerServiceTest {
    private final KnowledgeDocumentSearchService searchService = mock(KnowledgeDocumentSearchService.class);
    private final ObjectProvider<KnowledgeRagGenerationProvider> providerProvider = mock(ObjectProvider.class);
    private final KnowledgeRagGenerationProvider provider = mock(KnowledgeRagGenerationProvider.class);
    private final KnowledgeAnswerContextBuilder contextBuilder =
            new KnowledgeAnswerContextBuilder(new ObjectMapper(), 5, 12000);
    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
    private final KnowledgeDocumentAnswerService service = new KnowledgeDocumentAnswerService(
            searchService, contextBuilder, providerProvider, new ObjectMapper(), validator);

    @Test
    void returnsExplicitInsufficientAnswerWithoutCallingGeminiWhenSearchHasNoResults() {
        when(searchService.search("question", 5)).thenReturn(List.of());

        KnowledgeDocumentAnswerResponse response = service.answer(" question ");

        assertThat(response.isSufficient()).isFalse();
        assertThat(response.answer()).contains("documentation disponible ne permet pas");
        assertThat(response.sources()).isEmpty();
        verify(providerProvider, never()).getIfAvailable();
    }

    @Test
    void returnsSufficientAnswerWithOnlyBackendValidatedSources() {
        KnowledgeDocumentSearchResult found = result(61);
        when(searchService.search("question", 5)).thenReturn(List.of(found));
        when(providerProvider.getIfAvailable()).thenReturn(provider);
        when(provider.generate(
                org.mockito.ArgumentMatchers.eq("question"),
                org.mockito.ArgumentMatchers.contains("\"sourceId\":61")))
                .thenReturn("""
                        {"answer":"Redémarrez le client VPN.","isSufficient":true,
                         "limitations":[],"sourceIds":[61]}
                        """);

        KnowledgeDocumentAnswerResponse response = service.answer("question");

        assertThat(response.isSufficient()).isTrue();
        assertThat(response.answer()).isEqualTo("Redémarrez le client VPN.");
        assertThat(response.sources()).containsExactly(
                new com.assistia.dto.knowledge.KnowledgeDocumentAnswerSource(
                        7, "Guide VPN", 3, 61, 2, 4, 0.125));
    }

    @Test
    void preservesModelReportedInsufficiencyAndDropsUnknownSources() {
        when(searchService.search("question", 5)).thenReturn(List.of(result(61)));
        when(providerProvider.getIfAvailable()).thenReturn(provider);
        when(provider.generate(org.mockito.ArgumentMatchers.eq("question"), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn("""
                        {"answer":"Information partielle.","isSufficient":false,
                         "limitations":["La version de Windows manque."],"sourceIds":[61]}
                        """);

        KnowledgeDocumentAnswerResponse insufficient = service.answer("question");

        assertThat(insufficient.isSufficient()).isFalse();
        assertThat(insufficient.limitations()).contains("La version de Windows manque.");
        assertThat(insufficient.sources()).hasSize(1);

        when(provider.generate(org.mockito.ArgumentMatchers.eq("question"), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn("""
                        {"answer":"Réponse.","isSufficient":true,
                         "limitations":["1","2","3","4","5","6","7","8"],"sourceIds":[999]}
                        """);
        KnowledgeDocumentAnswerResponse unknownSource = service.answer("question");
        assertThat(unknownSource.isSufficient()).isFalse();
        assertThat(unknownSource.sources()).isEmpty();
        assertThat(unknownSource.limitations()).hasSize(8)
                .contains("Une référence de source non vérifiable a été ignorée.");
    }

    @Test
    void rejectsInvalidStructuredOutputAndMapsProviderFailures() {
        when(searchService.search("question", 5)).thenReturn(List.of(result(61)));
        when(providerProvider.getIfAvailable()).thenReturn(provider);

        when(provider.generate(org.mockito.ArgumentMatchers.eq("question"), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn("{\"answer\":\"sans les autres champs\"}");
        assertStatus(HttpStatus.BAD_GATEWAY);

        when(provider.generate(org.mockito.ArgumentMatchers.eq("question"), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn("not json");
        assertStatus(HttpStatus.BAD_GATEWAY);

        when(provider.generate(org.mockito.ArgumentMatchers.eq("question"), org.mockito.ArgumentMatchers.anyString()))
                .thenThrow(new GeminiProviderException(429));
        assertStatus(HttpStatus.TOO_MANY_REQUESTS);

        when(provider.generate(org.mockito.ArgumentMatchers.eq("question"), org.mockito.ArgumentMatchers.anyString()))
                .thenThrow(new GeminiProviderException(0));
        assertStatus(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void rejectsInvalidQuestionBeforeSearching() {
        assertThatThrownBy(() -> service.answer(" \n "))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(exception -> ((ResponseStatusException) exception).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        assertThatThrownBy(() -> service.answer("bad\u0000question"))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(exception -> ((ResponseStatusException) exception).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
        verify(searchService, never()).search(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any());
    }

    private void assertStatus(HttpStatus status) {
        assertThatThrownBy(() -> service.answer("question"))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(exception -> ((ResponseStatusException) exception).getStatusCode())
                .isEqualTo(status);
    }

    private static KnowledgeDocumentSearchResult result(long chunkId) {
        return new KnowledgeDocumentSearchResult(
                7, "Guide VPN", "NETWORK", 3, "vpn.md", null,
                chunkId, 2, "Redémarrer le client.", 4, null, null, 0.125);
    }
}
