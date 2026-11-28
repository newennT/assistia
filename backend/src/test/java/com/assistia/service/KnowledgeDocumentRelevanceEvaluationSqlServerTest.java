package com.assistia.service;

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
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** Live Gemini evaluation over fictional text, explicitly opt-in and isolated to AssistIAV6Test. */
@SpringBootTest(properties = "assistia.rag.enabled=true")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("sqlserver-v6")
@EnabledIfEnvironmentVariable(named = "ASSISTIA_GEMINI_RELEVANCE_EVAL", matches = "true")
class KnowledgeDocumentRelevanceEvaluationSqlServerTest {
    private static final String MODEL = "gemini-embedding-2";
    private static final int DIMENSIONS = 1536;
    private static final int LIMIT = 5;

    @Autowired KnowledgeChunkVectorRepository vectorRepository;
    @Autowired KnowledgeChunkRepository chunkRepository;
    @Autowired KnowledgeDocumentRepository documentRepository;
    @Autowired KnowledgeDocumentVersionRepository versionRepository;
    @Autowired UserRepository userRepository;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper objectMapper;

    @MockitoSpyBean(name = "geminiEmbeddingProvider")
    EmbeddingProvider provider;

    @DynamicPropertySource
    static void protectDatabaseAndRequireOptIns(DynamicPropertyRegistry registry) {
        if (!"true".equals(System.getenv("ASSISTIA_SQLSERVER_V6_TESTS"))) {
            throw new IllegalStateException("The AssistIAV6Test opt-in is required for relevance evaluation.");
        }
        if (System.getenv("GEMINI_API_KEY") == null || System.getenv("GEMINI_API_KEY").isBlank()) {
            throw new IllegalStateException("GEMINI_API_KEY is required for live relevance evaluation.");
        }
        SqlServerTestDatabaseGuard.registerAssistIAV6Database(registry);
    }

    @Test
    void measuresLegacyAndRetrievalQueryFormatsAgainstVersionedReferenceSet() throws IOException {
        ReferenceSet referenceSet = loadReferenceSet();
        String scope = "assistia-relevance-v" + referenceSet.version() + ":" + UUID.randomUUID();
        User publisher = userRepository.saveAndFlush(new User(
                "relevance-" + UUID.randomUUID() + "@assistia.local",
                "Synthetic", "Evaluator", UserRole.TECHNICIAN, "IT"));
        Map<String, Long> documentIds = indexReferenceDocuments(referenceSet, scope, publisher.getId());

        Map<String, Set<String>> judgments = new HashMap<>();
        Map<String, List<String>> legacyRankings = new HashMap<>();
        Map<String, List<String>> retrievalRankings = new HashMap<>();
        for (ReferenceQuestion question : referenceSet.questions()) {
            judgments.put(question.id(), Set.copyOf(question.relevantDocumentIds()));
            float[] legacyQuery = provider.embed(question.question(), question.question());
            List<String> legacy = vectorRepository.searchWithinSourceReference(
                            legacyQuery, LIMIT, MODEL, DIMENSIONS, scope).stream()
                    .map(result -> slugForDocument(result.documentId(), documentIds))
                    .toList();
            legacyRankings.put(question.id(), legacy);

            float[] retrievalQuery = provider.embedQuery(question.question());
            List<String> retrieval = vectorRepository.searchWithinSourceReference(
                            retrievalQuery, LIMIT, MODEL, DIMENSIONS, scope).stream()
                    .map(result -> slugForDocument(result.documentId(), documentIds))
                    .toList();
            retrievalRankings.put(question.id(), retrieval);
        }

        System.out.printf("Relevance evaluation dataset=v%d docs=%d questions=%d model=%s limit=%d%n",
                referenceSet.version(), referenceSet.documents().size(), referenceSet.questions().size(), MODEL, LIMIT);
        printScores("legacy title/text query", judgments, legacyRankings);
        printScores("Gemini retrieval query", judgments, retrievalRankings);
        printQuestionRanks(referenceSet.questions(), judgments, legacyRankings, retrievalRankings);
        assertThat(documentIds).hasSize(referenceSet.documents().size());
        assertThat(retrievalRankings).hasSize(referenceSet.questions().size());
    }

    private Map<String, Long> indexReferenceDocuments(ReferenceSet referenceSet, String scope, long publisherId) {
        Map<String, Long> ids = new HashMap<>();
        for (ReferenceDocument reference : referenceSet.documents()) {
            KnowledgeDocument document = documentRepository.saveAndFlush(new KnowledgeDocument(
                    reference.title(), reference.content(), KnowledgeDocumentCategory.valueOf(reference.category()),
                    scope));
            KnowledgeDocumentVersion version = versionRepository.saveAndFlush(new KnowledgeDocumentVersion(
                    document, 1, reference.id() + ".md", "text/markdown",
                    (long) reference.content().getBytes(java.nio.charset.StandardCharsets.UTF_8).length,
                    sha256(reference.id() + scope), "knowledge/" + document.getId() + "/1/" + UUID.randomUUID() + ".md"));
            KnowledgeChunk chunk = chunkRepository.saveAndFlush(
                    new KnowledgeChunk(document, 1, 0, reference.content(), 100));
            float[] documentVector = provider.embed(reference.title(), reference.content());
            assertThat(vectorRepository.saveEmbedding(
                    chunk.getId(), document.getId(), 1, documentVector, MODEL, DIMENSIONS)).isTrue();
            jdbc.update("UPDATE dbo.knowledge_documents SET current_version=1,indexing_version=1," +
                            "indexing_status='INDEXED' WHERE id=?",
                    document.getId());
            jdbc.update("UPDATE dbo.knowledge_document_versions SET published_at=SYSUTCDATETIME()," +
                            "published_by_id=? WHERE document_id=? AND document_version=1",
                    publisherId, document.getId());
            ids.put(reference.id(), document.getId());
        }
        return Map.copyOf(ids);
    }

    private void printScores(
            String label,
            Map<String, Set<String>> judgments,
            Map<String, List<String>> rankings) {
        for (int k : List.of(3, 5)) {
            var score = KnowledgeSearchRelevanceMetrics.evaluate(judgments, rankings, k);
            System.out.printf("%s P@%d=%.4f R@%d=%.4f MRR@%d=%.4f%n",
                    label, k, score.precisionAtK(), k, score.recallAtK(), k, score.meanReciprocalRank());
        }
    }

    private static void printQuestionRanks(
            List<ReferenceQuestion> questions,
            Map<String, Set<String>> judgments,
            Map<String, List<String>> legacy,
            Map<String, List<String>> retrieval) {
        for (ReferenceQuestion question : questions) {
            int legacyRank = firstRelevantRank(judgments.get(question.id()), legacy.get(question.id()));
            int retrievalRank = firstRelevantRank(judgments.get(question.id()), retrieval.get(question.id()));
            System.out.printf("%s legacyRank=%d retrievalRank=%d%n",
                    question.id(), legacyRank, retrievalRank);
        }
    }

    private static int firstRelevantRank(Set<String> relevant, List<String> ranked) {
        for (int i = 0; i < ranked.size(); i++) {
            if (relevant.contains(ranked.get(i))) {
                return i + 1;
            }
        }
        return 0;
    }

    private static String slugForDocument(long id, Map<String, Long> documentIds) {
        return documentIds.entrySet().stream()
                .filter(entry -> entry.getValue() == id)
                .map(Map.Entry::getKey)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Search returned a document outside the benchmark set."));
    }

    private ReferenceSet loadReferenceSet() throws IOException {
        try (InputStream input = getClass().getResourceAsStream("/knowledge-search-relevance-v1.json")) {
            if (input == null) {
                throw new IOException("The versioned relevance reference set is missing.");
            }
            return objectMapper.readValue(input, ReferenceSet.class);
        }
    }

    private static String sha256(String value) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }

    private record ReferenceSet(int version, List<ReferenceDocument> documents, List<ReferenceQuestion> questions) {
    }

    private record ReferenceDocument(String id, String title, String category, String content) {
    }

    private record ReferenceQuestion(String id, String question, List<String> relevantDocumentIds) {
    }
}
