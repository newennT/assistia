package com.assistia.service;

import com.assistia.dto.knowledge.KnowledgeDocumentAnswerResponse;
import com.assistia.dto.knowledge.KnowledgeDocumentAnswerSource;
import com.assistia.dto.knowledge.KnowledgeDocumentSearchResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class KnowledgeDocumentAnswerService {
    private static final String NO_DOCUMENTATION_ANSWER =
            "La documentation disponible ne permet pas de répondre suffisamment à cette question.";

    private final KnowledgeDocumentSearchService searchService;
    private final KnowledgeAnswerContextBuilder contextBuilder;
    private final ObjectProvider<KnowledgeRagGenerationProvider> generationProvider;
    private final ObjectMapper objectMapper;
    private final Validator validator;

    public KnowledgeDocumentAnswerService(
            KnowledgeDocumentSearchService searchService,
            KnowledgeAnswerContextBuilder contextBuilder,
            ObjectProvider<KnowledgeRagGenerationProvider> generationProvider,
            ObjectMapper objectMapper,
            Validator validator) {
        this.searchService = searchService;
        this.contextBuilder = contextBuilder;
        this.generationProvider = generationProvider;
        this.objectMapper = objectMapper;
        this.validator = validator;
    }

    public KnowledgeDocumentAnswerResponse answer(String question) {
        if (question == null || question.isBlank() || question.length() > 4000 || containsUnsupportedControl(question)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La question documentaire est invalide.");
        }

        List<KnowledgeDocumentSearchResult> results =
                searchService.search(question.strip(), contextBuilder.maxFragments());
        if (results.isEmpty()) {
            return insufficient(List.of("Aucun fragment documentaire publié ne correspond à la recherche."));
        }

        KnowledgeAnswerContextBuilder.Context context = contextBuilder.build(results);
        if (context.sources().isEmpty()) {
            return insufficient(List.of(
                    "Les fragments trouvés dépassent la limite de taille du contexte documentaire."));
        }

        KnowledgeRagGenerationProvider provider = generationProvider.getIfAvailable();
        if (provider == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "La génération de réponse documentaire n'est pas configurée.");
        }

        GeneratedKnowledgeAnswer generated = parseAndValidate(provider, question.strip(), context.documentsJson());
        return associateSources(generated, context.sources());
    }

    private GeneratedKnowledgeAnswer parseAndValidate(
            KnowledgeRagGenerationProvider provider, String question, String documentsJson) {
        final GeneratedKnowledgeAnswer generated;
        try {
            String response = provider.generate(question, documentsJson);
            generated = objectMapper.readValue(response, GeneratedKnowledgeAnswer.class);
        } catch (GeminiProviderException exception) {
            throw providerError(exception.getStatusCode());
        } catch (InvalidGeminiResponseException | JsonProcessingException exception) {
            throw invalidResponse();
        } catch (RuntimeException exception) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Le service de génération documentaire est momentanément indisponible.");
        }

        if (generated == null || !validator.validate(generated).isEmpty()) {
            throw invalidResponse();
        }
        return generated;
    }

    private KnowledgeDocumentAnswerResponse associateSources(
            GeneratedKnowledgeAnswer generated, List<KnowledgeDocumentSearchResult> contextSources) {
        Map<Long, KnowledgeDocumentSearchResult> allowedSources = new LinkedHashMap<>();
        for (KnowledgeDocumentSearchResult source : contextSources) {
            allowedSources.put(source.chunkId(), source);
        }

        List<KnowledgeDocumentAnswerSource> sources = new ArrayList<>();
        boolean unknownSource = false;
        for (Long sourceId : generated.sourceIds()) {
            KnowledgeDocumentSearchResult source = allowedSources.get(sourceId);
            if (source == null) {
                unknownSource = true;
            } else if (sources.stream().noneMatch(known -> known.chunkId() == source.chunkId())) {
                sources.add(new KnowledgeDocumentAnswerSource(
                        source.documentId(),
                        source.documentTitle(),
                        source.documentVersion(),
                        source.chunkId(),
                        source.chunkPosition(),
                        source.sourcePage(),
                        source.cosineDistance()));
            }
        }

        List<String> limitations = new ArrayList<>(generated.limitations().stream().map(String::strip).toList());
        boolean isSufficient = generated.isSufficient() && !unknownSource && !sources.isEmpty();
        if (unknownSource) {
            appendLimitation(limitations, "Une référence de source non vérifiable a été ignorée.");
        } else if (generated.isSufficient() && sources.isEmpty()) {
            appendLimitation(limitations, "Aucune source documentaire valide n'a été fournie pour étayer la réponse.");
        }

        return new KnowledgeDocumentAnswerResponse(
                generated.answer().strip(), isSufficient, List.copyOf(limitations), List.copyOf(sources));
    }

    private void appendLimitation(List<String> limitations, String limitation) {
        if (limitations.size() == 8) {
            limitations.removeLast();
        }
        limitations.add(limitation);
    }

    private KnowledgeDocumentAnswerResponse insufficient(List<String> limitations) {
        return new KnowledgeDocumentAnswerResponse(NO_DOCUMENTATION_ANSWER, false, limitations, List.of());
    }

    private ResponseStatusException providerError(int statusCode) {
        if (statusCode == 429) {
            return new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "La limite temporaire de requêtes Gemini est atteinte. Réessayez plus tard.");
        }
        if (statusCode == 408 || statusCode == 504) {
            return new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT,
                    "Gemini n'a pas répondu à temps. Réessayez.");
        }
        if (statusCode == 401 || statusCode == 403) {
            return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "La configuration Gemini est invalide ou indisponible.");
        }
        if (statusCode >= 400 && statusCode < 500) {
            return new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "Gemini n'a pas pu produire une réponse valide.");
        }
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Le service Gemini est momentanément indisponible.");
    }

    private ResponseStatusException invalidResponse() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                "Gemini a renvoyé une réponse documentaire incomplète ou invalide.");
    }

    private boolean containsUnsupportedControl(String question) {
        return question.codePoints().anyMatch(codePoint ->
                Character.isISOControl(codePoint)
                        && codePoint != '\n'
                        && codePoint != '\r'
                        && codePoint != '\t');
    }
}
