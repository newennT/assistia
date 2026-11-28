package com.assistia.service;

import com.assistia.entity.KnowledgeChunk;
import com.assistia.entity.KnowledgeDocument;
import com.assistia.entity.KnowledgeDocumentCategory;
import com.assistia.entity.KnowledgeDocumentVersion;
import com.assistia.repository.KnowledgeChunkRepository;
import com.assistia.repository.KnowledgeChunkVectorRepository;
import com.assistia.repository.KnowledgeDocumentRepository;
import com.assistia.repository.KnowledgeDocumentVersionRepository;
import com.assistia.support.SqlServerTestDatabaseGuard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/** Opt-in only; operates on the isolated AssistIAV6Test SQL Server database. */
@SpringBootTest(properties = "assistia.rag.enabled=true")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("sqlserver-v6")
@EnabledIfEnvironmentVariable(named = "ASSISTIA_SQLSERVER_V6_TESTS", matches = "true")
class KnowledgeDocumentSearchSqlServerTest {
    private static final String MODEL = "gemini-embedding-2";

    @Autowired KnowledgeDocumentSearchService searchService;
    @Autowired KnowledgeDocumentRepository documents;
    @Autowired KnowledgeDocumentVersionRepository versions;
    @Autowired KnowledgeChunkRepository chunks;
    @Autowired KnowledgeChunkVectorRepository vectors;
    @Autowired JdbcTemplate jdbc;

    @MockitoBean(name = "geminiEmbeddingProvider")
    EmbeddingProvider provider;

    @DynamicPropertySource
    static void protectTestDatabase(DynamicPropertyRegistry registry) {
        SqlServerTestDatabaseGuard.registerAssistIAV6Database(registry);
    }

    @Test
    void ranksPublishedCurrentChunksAndExcludesIneligibleSources() {
        String marker = UUID.randomUUID().toString();
        int queryAxis = ThreadLocalRandom.current().nextInt(100, 1534);
        int nearAxis = queryAxis + 1;
        int farAxis = queryAxis + 2;
        float[] query = unitVector(queryAxis);
        float[] nearVector = angledVector(queryAxis, nearAxis, 0.1);
        float[] farVector = angledVector(queryAxis, farAxis, 0.25);
        when(provider.embedQuery("VPN at home")).thenReturn(query);

        Fixture exact = createIndexedDocument("exact match " + marker, 1, false);
        KnowledgeChunk exactChunk = addChunk(
                exact, 1, 0, "exact " + marker, query, 4, 12L, 34L);

        addChunk(createIndexedDocument("near match " + marker, 1, false),
                1, 0, "near " + marker, nearVector);
        Fixture far = createIndexedDocument("far match " + marker, 1, false);
        addChunk(far, 1, 0, "far " + marker, farVector);

        Fixture oldVersion = createIndexedDocument("old version", 2, false);
        KnowledgeChunk oldChunk = addChunk(oldVersion, 1, 0, "historical exact", query);
        addChunk(oldVersion, 2, 0, "current version", vector(0.0f, 1.0f));

        Fixture archived = createIndexedDocument("archived", 1, true);
        KnowledgeChunk archivedChunk = addChunk(archived, 1, 0, "archived exact", query);

        Fixture notIndexed = createDocument("not indexed", 1, "READY_TO_PUBLISH", false);
        KnowledgeChunk candidateChunk = addChunk(notIndexed, 1, 0, "candidate exact", query);

        Fixture missingEmbedding = createIndexedDocument("missing embedding", 1, false);
        addChunk(missingEmbedding, 1, 0, "no vector", null);

        Fixture wrongModel = createIndexedDocument("wrong model", 1, false);
        KnowledgeChunk wrongModelChunk = addChunk(wrongModel, 1, 0, "other model", query);
        jdbc.update("UPDATE dbo.knowledge_chunks SET embedding_model=? WHERE id=?",
                "incompatible-model", wrongModelChunk.getId());

        Fixture missingDimension = createIndexedDocument("missing dimension", 1, false);
        KnowledgeChunk missingDimensionChunk =
                addChunk(missingDimension, 1, 0, "no dimension metadata", query);
        jdbc.update("UPDATE dbo.knowledge_chunks SET embedding_dimension=NULL WHERE id=?",
                missingDimensionChunk.getId());

        var limited = searchService.search("VPN at home", 2);
        assertThat(limited).hasSize(2);
        assertThat(limited.get(0).chunkId()).isEqualTo(exactChunk.getId());
        assertThat(limited.get(1).content()).isEqualTo("near " + marker);
        assertThat(limited.get(0).cosineDistance()).isLessThan(limited.get(1).cosineDistance());

        var all = searchService.search("VPN at home", 20);
        List<Long> chunkIds = all.stream().map(result -> result.chunkId()).toList();
        assertThat(chunkIds).contains(exactChunk.getId(), chunks.findAllByDocumentIdAndDocumentVersionOrderByChunkPosition(
                far.document().getId(), 1).getFirst().getId());
        assertThat(chunkIds).doesNotContain(
                oldChunk.getId(),
                archivedChunk.getId(),
                candidateChunk.getId(),
                chunks.findAllByDocumentIdAndDocumentVersionOrderByChunkPosition(
                        missingEmbedding.document().getId(), 1).getFirst().getId(),
                wrongModelChunk.getId(),
                missingDimensionChunk.getId());

        var citation = all.stream().filter(result -> result.chunkId() == exactChunk.getId()).findFirst().orElseThrow();
        assertThat(citation.documentTitle()).startsWith("exact match ");
        assertThat(citation.category()).isEqualTo("NETWORK");
        assertThat(citation.documentVersion()).isEqualTo(1);
        assertThat(citation.originalFilename()).isEqualTo("source-1.md");
        assertThat(citation.sourcePage()).isEqualTo(4);
        assertThat(citation.sourceStartOffset()).isEqualTo(12L);
        assertThat(citation.sourceEndOffset()).isEqualTo(34L);
    }

    private Fixture createIndexedDocument(String title, int currentVersion, boolean archived) {
        return createDocument(title, currentVersion, "INDEXED", archived);
    }

    private Fixture createDocument(String title, int currentVersion, String status, boolean archived) {
        KnowledgeDocument document = documents.saveAndFlush(new KnowledgeDocument(
                title + " " + UUID.randomUUID(), "Synthetic test content", KnowledgeDocumentCategory.NETWORK,
                "source://" + title));
        Fixture fixture = new Fixture(document, new ArrayList<>());
        for (int version = 1; version <= currentVersion; version++) {
            addVersion(document, version);
        }
        jdbc.update("UPDATE dbo.knowledge_documents SET current_version=?,indexing_version=?," +
                        "indexing_status=?,archived_at=CASE WHEN ?=1 THEN SYSUTCDATETIME() ELSE NULL END WHERE id=?",
                currentVersion, currentVersion, status, archived ? 1 : 0, document.getId());
        return fixture;
    }

    private void addVersion(KnowledgeDocument document, int version) {
        String hash = UUID.randomUUID().toString().replace("-", "").repeat(2);
        versions.saveAndFlush(new KnowledgeDocumentVersion(
                document, version, "source-" + version + ".md", "text/markdown", 32L, hash,
                "knowledge/" + document.getId() + "/" + version + "/" + UUID.randomUUID() + ".md"));
    }

    private KnowledgeChunk addChunk(Fixture fixture, int version, int position, String content, float[] vector) {
        return addChunk(fixture, version, position, content, vector, null, null, null);
    }

    private KnowledgeChunk addChunk(
            Fixture fixture,
            int version,
            int position,
            String content,
            float[] vector,
            Integer sourcePage,
            Long sourceStartOffset,
            Long sourceEndOffset) {
        KnowledgeChunk newChunk = new KnowledgeChunk(fixture.document(), version, position, content, 4);
        newChunk.setSourcePage(sourcePage);
        newChunk.setSourceStartOffset(sourceStartOffset);
        newChunk.setSourceEndOffset(sourceEndOffset);
        KnowledgeChunk chunk = chunks.saveAndFlush(newChunk);
        fixture.chunks().add(chunk);
        if (vector != null) {
            assertThat(vectors.saveEmbedding(chunk.getId(), fixture.document().getId(), version,
                    vector, MODEL, 1536)).isTrue();
        }
        return chunk;
    }

    private static float[] vector(float first, float second) {
        float[] vector = new float[1536];
        vector[0] = first;
        vector[1] = second;
        return vector;
    }

    private static float[] unitVector(int axis) {
        float[] vector = new float[1536];
        vector[axis] = 1.0f;
        return vector;
    }

    private static float[] angledVector(int axis, int orthogonalAxis, double angle) {
        float[] vector = new float[1536];
        vector[axis] = (float) Math.cos(angle);
        vector[orthogonalAxis] = (float) Math.sin(angle);
        return vector;
    }

    private record Fixture(KnowledgeDocument document, List<KnowledgeChunk> chunks) {
    }
}
