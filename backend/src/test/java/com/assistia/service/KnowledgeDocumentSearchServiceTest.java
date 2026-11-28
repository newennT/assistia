package com.assistia.service;

import com.assistia.repository.KnowledgeChunkVectorRepository;
import com.assistia.repository.KnowledgeChunkVectorRepository.KnowledgeChunkSearchResult;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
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

class KnowledgeDocumentSearchServiceTest {
    private static final String MODEL = "gemini-embedding-2";
    private final KnowledgeChunkVectorRepository chunks = mock(KnowledgeChunkVectorRepository.class);
    private final ObjectProvider<EmbeddingProvider> providerProvider = mock(ObjectProvider.class);
    private final EmbeddingProvider provider = mock(EmbeddingProvider.class);
    private final KnowledgeDocumentSearchService service =
            new KnowledgeDocumentSearchService(chunks, providerProvider, MODEL, 1536);

    @Test
    void embedsQuestionAndReturnsLimitedResults() {
        float[] vector = validVector();
        KnowledgeChunkSearchResult match = new KnowledgeChunkSearchResult(
                7, "VPN guide", "NETWORK", "wiki://vpn", 3, "vpn.md",
                81, 2, "Reconnect to the VPN.", null, null, null, 0.125);
        when(providerProvider.getIfAvailable()).thenReturn(provider);
        when(provider.embedQuery("VPN à domicile")).thenReturn(vector);
        when(chunks.search(vector, 2, MODEL, 1536)).thenReturn(List.of(match));

        List<com.assistia.dto.knowledge.KnowledgeDocumentSearchResult> results =
                service.search("  VPN à domicile  ", 2);

        assertThat(results).hasSize(1);
        assertThat(results.getFirst().documentId()).isEqualTo(7);
        assertThat(results.getFirst().documentVersion()).isEqualTo(3);
        assertThat(results.getFirst().cosineDistance()).isEqualTo(0.125);
        verify(provider).embedQuery("VPN à domicile");
        verify(chunks).search(vector, 2, MODEL, 1536);
    }

    @Test
    void usesDefaultLimitAndAllowsNoMatches() {
        float[] vector = validVector();
        when(providerProvider.getIfAvailable()).thenReturn(provider);
        when(provider.embedQuery("question")).thenReturn(vector);
        when(chunks.search(vector, 5, MODEL, 1536)).thenReturn(List.of());

        assertThat(service.search("question", null)).isEmpty();
    }

    @Test
    void rejectsInvalidQuestionAndLimitBeforeCallingProvider() {
        assertBadRequest(() -> service.search("  ", 5));
        assertBadRequest(() -> service.search("question", 0));
        assertBadRequest(() -> service.search("question", 21));

        verify(providerProvider, never()).getIfAvailable();
    }

    @Test
    void reportsMissingProviderAndProviderFailures() {
        when(providerProvider.getIfAvailable()).thenReturn(null);
        assertStatus(() -> service.search("question", 5), HttpStatus.SERVICE_UNAVAILABLE);

        when(providerProvider.getIfAvailable()).thenReturn(provider);
        when(provider.embedQuery("temporary")).thenThrow(new EmbeddingProviderException("temporary", true));
        assertStatus(() -> service.search("temporary", 5), HttpStatus.SERVICE_UNAVAILABLE);

        when(provider.embedQuery("rejected")).thenThrow(new EmbeddingProviderException("rejected", false));
        assertStatus(() -> service.search("rejected", 5), HttpStatus.BAD_GATEWAY);
    }

    @Test
    void rejectsInvalidQueryVectorsBeforeRepositorySearch() {
        when(providerProvider.getIfAvailable()).thenReturn(provider);
        when(provider.embedQuery("short")).thenReturn(new float[1535]);
        assertStatus(() -> service.search("short", 5), HttpStatus.BAD_GATEWAY);

        float[] nonFinite = validVector();
        nonFinite[4] = Float.NaN;
        when(provider.embedQuery("non-finite")).thenReturn(nonFinite);
        assertStatus(() -> service.search("non-finite", 5), HttpStatus.BAD_GATEWAY);

        verify(chunks, never()).search(
                org.mockito.ArgumentMatchers.any(float[].class),
                org.mockito.ArgumentMatchers.anyInt(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyInt());
    }

    private static float[] validVector() {
        float[] vector = new float[1536];
        vector[0] = 1.0f;
        return vector;
    }

    private static void assertBadRequest(ThrowingCallable action) {
        assertStatus(action, HttpStatus.BAD_REQUEST);
    }

    private static void assertStatus(ThrowingCallable action, HttpStatus status) {
        assertThatThrownBy(action)
                .isInstanceOf(ResponseStatusException.class)
                .extracting(exception -> ((ResponseStatusException) exception).getStatusCode())
                .isEqualTo(status);
    }
}
