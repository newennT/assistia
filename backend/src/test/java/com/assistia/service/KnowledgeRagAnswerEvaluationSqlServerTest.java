package com.assistia.service;

import com.assistia.dto.knowledge.KnowledgeDocumentSearchResult;
import com.assistia.entity.KnowledgeChunk;
import com.assistia.entity.KnowledgeDocument;
import com.assistia.entity.KnowledgeDocumentCategory;
import com.assistia.entity.KnowledgeDocumentVersion;
import com.assistia.entity.User;
import com.assistia.entity.UserRole;
import com.assistia.repository.KnowledgeChunkRepository;
import com.assistia.repository.KnowledgeChunkVectorRepository;
import com.assistia.repository.KnowledgeDocumentRepository;
import com.assistia.repository.KnowledgeDocumentVersionRepository;
import com.assistia.repository.UserRepository;
import com.assistia.support.SqlServerTestDatabaseGuard;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;

@SpringBootTest(properties = "assistia.rag.enabled=true")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("sqlserver-v6")
@EnabledIfEnvironmentVariable(named = "ASSISTIA_GEMINI_RAG_EVAL", matches = "true")
class KnowledgeRagAnswerEvaluationSqlServerTest {
    private static final String EMBEDDING_MODEL = "gemini-embedding-2";
    private static final int DIMENSIONS = 1536;

    @Autowired KnowledgeDocumentAnswerService answerService;
    @Autowired KnowledgeChunkVectorRepository vectorRepository;
    @Autowired KnowledgeChunkRepository chunkRepository;
    @Autowired KnowledgeDocumentRepository documentRepository;
    @Autowired KnowledgeDocumentVersionRepository versionRepository;
    @Autowired UserRepository userRepository;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper objectMapper;

    @Value("${assistia.gemini.model}")
    String generationModel;

    @Value("${assistia.embedding.model}")
    String embeddingModel;

    @Value("${assistia.embedding.output-dimensions}")
    int embeddingDimensions;

    @Value("${assistia.rag.context.max-fragments}")
    int contextMaxFragments;

    @Value("${assistia.rag.context.max-characters}")
    int contextMaxCharacters;

    @MockitoSpyBean(name = "geminiEmbeddingProvider")
    EmbeddingProvider embeddingProvider;

    @MockitoSpyBean
    KnowledgeDocumentSearchService searchService;

    @MockitoSpyBean(name = "geminiKnowledgeRagGenerationProvider")
    KnowledgeRagGenerationProvider generationProvider;

    private final AtomicReference<String> sourceScope = new AtomicReference<>();
    private final AtomicReference<String> transmittedContext = new AtomicReference<>();
    private final AtomicReference<String> rawModelResponse = new AtomicReference<>();

    @DynamicPropertySource
    static void protectDatabaseAndRequireOptIns(DynamicPropertyRegistry registry) {
        if (!"true".equals(System.getenv("ASSISTIA_SQLSERVER_V6_TESTS"))) {
            throw new IllegalStateException("The AssistIAV6Test opt-in is required for RAG evaluation.");
        }
        if (System.getenv("GEMINI_API_KEY") == null || System.getenv("GEMINI_API_KEY").isBlank()) {
            throw new IllegalStateException("GEMINI_API_KEY is required for live RAG evaluation.");
        }
        SqlServerTestDatabaseGuard.registerAssistIAV6Database(registry);
    }

    @Test
    void evaluatesRagAnswersAgainstSyntheticReferenceSet() throws IOException {
        KnowledgeRagEvaluationDataset dataset = KnowledgeRagEvaluationDataset.load(objectMapper);
        KnowledgeRagEvaluationDataset.DocumentFixture fixture = loadDocumentFixture(dataset.documentFixture());
        dataset.validate(fixture);

        String scope = "assistia-rag-eval-v" + dataset.version() + ":" + UUID.randomUUID();
        sourceScope.set(scope);
        Map<String, Long> documentIds = indexReferenceDocuments(fixture, scope);
        Map<Long, String> fixtureIdsByDocumentId = new HashMap<>();
        documentIds.forEach((fixtureId, databaseId) -> fixtureIdsByDocumentId.put(databaseId, fixtureId));
        installScopedSearch(fixtureIdsByDocumentId);
        installContextCapture();

        List<KnowledgeRagEvaluationMetrics.RawResult> rawResults = new ArrayList<>();
        for (KnowledgeRagEvaluationDataset.Question question : dataset.questions()) {
            transmittedContext.set(null);
            rawModelResponse.set(null);
            KnowledgeDocumentAnswerServiceResult response;
            String error = null;
            try {
                var answer = answerService.answer(question.question());
                response = KnowledgeDocumentAnswerServiceResult.from(answer, fixtureIdsByDocumentId);
            } catch (ResponseStatusException exception) {
                response = null;
                error = Integer.toString(exception.getStatusCode().value());
            } catch (RuntimeException exception) {
                response = null;
                error = "UNEXPECTED_RUNTIME_ERROR";
            }

            List<KnowledgeRagEvaluationMetrics.ContextFragment> context =
                    capturedContext(fixtureIdsByDocumentId);
            List<String> contextSourceIds = context.stream()
                    .map(KnowledgeRagEvaluationMetrics.ContextFragment::sourceId).toList();
            List<String> modelSourceIds = capturedModelSourceIds(context);
            rawResults.add(new KnowledgeRagEvaluationMetrics.RawResult(
                    question.id(),
                    response == null ? null : response.answer(),
                    response == null ? null : response.isSufficient(),
                    response == null ? List.of() : response.limitations(),
                    modelSourceIds,
                    response == null ? List.of() : response.citedSourceIds(),
                    contextSourceIds,
                    context,
                    response == null ? List.of() : response.sources(),
                    error));
        }

        var evaluation = KnowledgeRagEvaluationMetrics.evaluate(dataset.questions(), rawResults);
        var overall = KnowledgeRagEvaluationMetrics.aggregate(evaluation.questions());
        Map<String, KnowledgeRagEvaluationMetrics.Aggregate> byCategory = new LinkedHashMap<>();
        for (KnowledgeRagEvaluationDataset.QuestionCategory category
                : KnowledgeRagEvaluationDataset.QuestionCategory.values()) {
            List<KnowledgeRagEvaluationMetrics.QuestionResult> categoryResults = evaluation.questions().stream()
                    .filter(result -> result.category() == category)
                    .toList();
            byCategory.put(category.name(), KnowledgeRagEvaluationMetrics.aggregate(categoryResults));
        }

        String runId = UUID.randomUUID().toString();
        KnowledgeRagEvaluationReport baseline = readBaseline(dataset, fixture.version());
        Path reportPath = reportPath(runId);
        if (baseline != null && reportPath.toAbsolutePath().normalize()
                .equals(Path.of(System.getenv("ASSISTIA_RAG_EVALUATION_BASELINE"))
                        .toAbsolutePath().normalize())) {
            throw new IllegalArgumentException("The evaluation report must not overwrite its baseline.");
        }
        KnowledgeRagEvaluationReport report = new KnowledgeRagEvaluationReport(
                runId,
                Instant.now().toString(),
                dataset.version(),
                fixture.version(),
                generationModel,
                embeddingModel,
                contextMaxFragments,
                contextMaxCharacters,
                evaluation.questions().size(),
                overall.errorCount() == 0 ? "COMPLETE" : "PARTIAL",
                overall,
                Map.copyOf(byCategory),
                evaluation.questions(),
                KnowledgeRagEvaluationComparison.compare(baseline, overall, byCategory));
        writeReport(reportPath, report);
        System.out.printf(
                "RAG evaluation run=%s status=%s dataset=v%d model=%s questions=%d behaviorAccuracy=%s "
                        + "citationPrecision=%s citationRecall=%s report=%s%n",
                report.runId(), report.status(), report.referenceSetVersion(), report.generationModel(),
                report.questionCount(), report.overall().behaviorAccuracy(), report.overall().citationPrecision(),
                report.overall().citationRecall(), reportPath.toAbsolutePath());
        for (var entry : report.byCategory().entrySet()) {
            System.out.printf("RAG evaluation category=%s behaviorAccuracy=%s correctAnswers=%d/%d "
                            + "correctAbstentions=%d overAnswers=%d errors=%d%n",
                    entry.getKey(), entry.getValue().behaviorAccuracy(), entry.getValue().correctAnswerCount(),
                    entry.getValue().questionCount(), entry.getValue().correctAbstentionCount(),
                    entry.getValue().overAnswerCount(), entry.getValue().errorCount());
        }
    }

    private KnowledgeRagEvaluationDataset.DocumentFixture loadDocumentFixture(String fixtureName)
            throws IOException {
        if (!"knowledge-search-relevance-v1.json".equals(fixtureName)) {
            throw new IllegalArgumentException("The RAG reference set must use the pinned document fixture.");
        }
        try (InputStream input = getClass().getResourceAsStream("/" + fixtureName)) {
            if (input == null) {
                throw new IOException("The referenced document fixture is missing.");
            }
            return objectMapper.readValue(input, KnowledgeRagEvaluationDataset.DocumentFixture.class);
        }
    }

    private Map<String, Long> indexReferenceDocuments(
            KnowledgeRagEvaluationDataset.DocumentFixture fixture, String scope) {
        User publisher = userRepository.saveAndFlush(new User(
                "rag-eval-" + UUID.randomUUID() + "@assistia.local",
                "Synthetic", "Evaluator", UserRole.TECHNICIAN, "IT"));
        Map<String, Long> ids = new HashMap<>();
        for (KnowledgeRagEvaluationDataset.ReferenceDocument reference : fixture.documents()) {
            KnowledgeDocument document = documentRepository.saveAndFlush(new KnowledgeDocument(
                    reference.title(),
                    reference.content(),
                    KnowledgeDocumentCategory.valueOf(reference.category()),
                    scope));
            KnowledgeDocumentVersion version = versionRepository.saveAndFlush(new KnowledgeDocumentVersion(
                    document,
                    1,
                    reference.id() + ".md",
                    "text/markdown",
                    (long) reference.content().getBytes(StandardCharsets.UTF_8).length,
                    sha256(reference.id() + scope),
                    "knowledge/" + document.getId() + "/1/" + UUID.randomUUID() + ".md"));
            KnowledgeChunk chunk = chunkRepository.saveAndFlush(
                    new KnowledgeChunk(document, 1, 0, reference.content(), 100));
            float[] embedding = embeddingProvider.embed(reference.title(), reference.content());
            if (!vectorRepository.saveEmbedding(
                    chunk.getId(), document.getId(), 1, embedding, embeddingModel, embeddingDimensions)) {
                throw new IllegalStateException("A synthetic evaluation embedding was not persisted.");
            }
            jdbc.update("UPDATE dbo.knowledge_documents SET current_version=1,indexing_version=1," +
                            "indexing_status='INDEXED' WHERE id=?",
                    document.getId());
            jdbc.update("UPDATE dbo.knowledge_document_versions SET published_at=SYSUTCDATETIME()," +
                            "published_by_id=? WHERE document_id=? AND document_version=1",
                    publisher.getId(), document.getId());
            ids.put(reference.id(), document.getId());
        }
        return Map.copyOf(ids);
    }

    private void installScopedSearch(Map<Long, String> fixtureIdsByDocumentId) {
        doAnswer(invocation -> {
            String question = invocation.getArgument(0);
            int limit = invocation.getArgument(1);
            float[] vector = embeddingProvider.embedQuery(question);
            return vectorRepository.searchWithinSourceReference(
                            vector, limit, embeddingModel, embeddingDimensions, sourceScope.get()).stream()
                    .map(KnowledgeDocumentSearchResult::from)
                    .toList();
        }).when(searchService).search(anyString(), anyInt());
        if (fixtureIdsByDocumentId.isEmpty()) {
            throw new IllegalStateException("The synthetic document fixture is empty.");
        }
    }

    private void installContextCapture() {
        doAnswer(invocation -> {
            transmittedContext.set(invocation.getArgument(1));
            String response = (String) invocation.callRealMethod();
            rawModelResponse.set(response);
            return response;
        }).when(generationProvider).generate(anyString(), anyString());
    }

    private List<KnowledgeRagEvaluationMetrics.ContextFragment> capturedContext(
            Map<Long, String> fixtureIdsByDocumentId) {
        String serialized = transmittedContext.get();
        if (serialized == null || serialized.equals("[]")) {
            return List.of();
        }
        try {
            List<SerializedContextFragment> fragments = objectMapper.readValue(
                    serialized,
                    objectMapper.getTypeFactory().constructCollectionType(List.class, SerializedContextFragment.class));
            return fragments.stream().map(fragment -> {
                String fixtureId = fixtureIdsByDocumentId.get(fragment.documentId());
                if (fixtureId == null) {
                    throw new IllegalStateException("The RAG context contains a document outside the fixture.");
                }
                return new KnowledgeRagEvaluationMetrics.ContextFragment(
                        fixtureId + ":" + fragment.chunkPosition(),
                        fixtureId,
                        fragment.documentVersion(),
                        fragment.chunkPosition(),
                        fragment.content());
            }).toList();
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("The captured RAG context is invalid.", exception);
        }
    }

    private List<String> capturedModelSourceIds(
            List<KnowledgeRagEvaluationMetrics.ContextFragment> context) {
        String response = rawModelResponse.get();
        if (response == null) {
            return List.of();
        }
        try {
            GeneratedKnowledgeAnswer generated = objectMapper.readValue(response, GeneratedKnowledgeAnswer.class);
            if (generated.sourceIds() == null) {
                return List.of("invalid-source-list");
            }
            Map<Long, String> contextIdsByChunk = new HashMap<>();
            for (KnowledgeRagEvaluationMetrics.ContextFragment fragment : context) {
                String[] parts = fragment.sourceId().split(":", 2);
                contextIdsByChunk.put(Long.parseLong(parts[1]), fragment.sourceId());
            }
            return generated.sourceIds().stream()
                    .map(id -> contextIdsByChunk.getOrDefault(id, "unknown:" + id))
                    .toList();
        } catch (JsonProcessingException exception) {
            return List.of("invalid-model-response");
        }
    }

    private KnowledgeRagEvaluationReport readBaseline(
            KnowledgeRagEvaluationDataset dataset, int documentFixtureVersion) throws IOException {
        String configuredPath = System.getenv("ASSISTIA_RAG_EVALUATION_BASELINE");
        if (configuredPath == null || configuredPath.isBlank()) {
            return null;
        }
        KnowledgeRagEvaluationReport baseline =
                objectMapper.readValue(Path.of(configuredPath).toFile(), KnowledgeRagEvaluationReport.class);
        List<String> expectedQuestionIds = dataset.questions().stream()
                .map(KnowledgeRagEvaluationDataset.Question::id).toList();
        List<String> baselineQuestionIds = baseline.questions().stream()
                .map(KnowledgeRagEvaluationMetrics.QuestionResult::questionId).toList();
        if (baseline.referenceSetVersion() != dataset.version()
                || baseline.documentFixtureVersion() != documentFixtureVersion
                || !expectedQuestionIds.equals(baselineQuestionIds)) {
            throw new IllegalArgumentException("The baseline report uses a different RAG reference set.");
        }
        return baseline;
    }

    private Path reportPath(String runId) {
        String configuredPath = System.getenv("ASSISTIA_RAG_EVALUATION_REPORT");
        return configuredPath == null || configuredPath.isBlank()
                ? Path.of("target", "rag-evaluation", "rag-evaluation-" + runId + ".json")
                : Path.of(configuredPath);
    }

    private void writeReport(Path path, KnowledgeRagEvaluationReport report) throws IOException {
        Path parent = path.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(
                path,
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(report),
                StandardCharsets.UTF_8);
    }

    private static String sha256(String value) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }

    private record SerializedContextFragment(
            long sourceId,
            long documentId,
            Integer documentVersion,
            int chunkPosition,
            Integer sourcePage,
            String content) {
    }

    private record KnowledgeDocumentAnswerServiceResult(
            String answer,
            Boolean isSufficient,
            List<String> limitations,
            List<String> citedSourceIds,
            List<KnowledgeRagEvaluationMetrics.CitedSource> sources) {

        private static KnowledgeDocumentAnswerServiceResult from(
                com.assistia.dto.knowledge.KnowledgeDocumentAnswerResponse response,
                Map<Long, String> fixtureIdsByDocumentId) {
            List<KnowledgeRagEvaluationMetrics.CitedSource> sources = response.sources().stream()
                    .map(source -> {
                        String fixtureId = fixtureIdsByDocumentId.get(source.documentId());
                        if (fixtureId == null) {
                            throw new IllegalStateException("The RAG answer cites a document outside the fixture.");
                        }
                        return new KnowledgeRagEvaluationMetrics.CitedSource(
                                fixtureId + ":" + source.chunkPosition(),
                                fixtureId,
                                source.documentVersion(),
                                source.chunkPosition(),
                                source.sourcePage(),
                                source.cosineDistance());
                    })
                    .toList();
            return new KnowledgeDocumentAnswerServiceResult(
                    response.answer(),
                    response.isSufficient(),
                    response.limitations(),
                    sources.stream().map(KnowledgeRagEvaluationMetrics.CitedSource::sourceId).toList(),
                    sources);
        }
    }
}
