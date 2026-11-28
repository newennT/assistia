package com.assistia.service;

import com.assistia.entity.KnowledgeChunk;
import com.assistia.entity.KnowledgeDocument;
import com.assistia.entity.KnowledgeDocumentCategory;
import com.assistia.entity.User;
import com.assistia.entity.UserRole;
import com.assistia.repository.KnowledgeChunkRepository;
import com.assistia.repository.KnowledgeChunkVectorRepository;
import com.assistia.repository.KnowledgeDocumentRepository;
import com.assistia.repository.UserRepository;
import com.assistia.service.ingestion.ChunkDraft;
import com.assistia.service.ingestion.ExtractedPage;
import com.assistia.service.ingestion.KnowledgeDocumentLifecycleService;
import com.assistia.service.ingestion.StoredDocument;
import com.assistia.support.SqlServerTestDatabaseGuard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Opt-in only; the database name is checked before Spring opens a connection. */
@SpringBootTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("sqlserver-v6")
@EnabledIfEnvironmentVariable(named = "ASSISTIA_SQLSERVER_V6_TESTS", matches = "true")
class KnowledgeDocumentPublicationSqlServerTest {
    private static final String MODEL = "gemini-embedding-2";

    @Autowired KnowledgeDocumentRepository documents;
    @Autowired KnowledgeDocumentPublicationService publication;
    @Autowired KnowledgeDocumentLifecycleService lifecycle;
    @Autowired KnowledgeChunkRepository chunks;
    @Autowired KnowledgeChunkVectorRepository vectors;
    @Autowired UserRepository users;
    @Autowired JdbcTemplate jdbc;

    @DynamicPropertySource
    static void protectTestDatabase(DynamicPropertyRegistry registry) {
        SqlServerTestDatabaseGuard.registerAssistIAV6Database(registry);
    }

    @Test
    void publishesAtomicallyAuditsAndPreservesHistoricalChunks() {
        Fixture fixture = readyCandidate();

        var published = publication.publish(
                fixture.document().getId(), fixture.candidate().version(), fixture.publisher().getId());

        assertThat(published.getCurrentVersion()).isEqualTo(2);
        assertThat(published.getIndexingStatus().name()).isEqualTo("INDEXED");
        assertThat(jdbc.queryForObject("SELECT current_version FROM dbo.knowledge_documents WHERE id=?",
                Integer.class, fixture.document().getId())).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT indexing_status FROM dbo.knowledge_documents WHERE id=?",
                String.class, fixture.document().getId())).isEqualTo("INDEXED");
        assertThat(jdbc.queryForObject("SELECT expected_chunk_count FROM dbo.knowledge_document_versions " +
                        "WHERE document_id=? AND document_version=2", Integer.class, fixture.document().getId()))
                .isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT published_at FROM dbo.knowledge_document_versions " +
                        "WHERE document_id=? AND document_version=2", java.time.LocalDateTime.class,
                fixture.document().getId())).isNotNull();
        assertThat(jdbc.queryForObject("SELECT published_by_id FROM dbo.knowledge_document_versions " +
                        "WHERE document_id=? AND document_version=2", Long.class, fixture.document().getId()))
                .isEqualTo(fixture.publisher().getId());
        assertThat(jdbc.queryForObject("SELECT content FROM dbo.knowledge_chunks WHERE id=?",
                String.class, fixture.publishedChunk().getId())).isEqualTo("historical fragment");
        assertThat(chunks.countByDocumentIdAndDocumentVersion(fixture.document().getId(), 1)).isEqualTo(1);
    }

    @Test
    void failedValidationDoesNotPublishAndKeepsPreviousVersionCurrent() {
        Fixture fixture = readyCandidate();
        KnowledgeChunk candidateChunk = fixture.candidateChunks().getFirst();
        assertThat(jdbc.update("UPDATE dbo.knowledge_chunks SET embedding=NULL " +
                        "WHERE id=? AND document_id=? AND document_version=?",
                candidateChunk.getId(), fixture.document().getId(), fixture.candidate().version()))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM dbo.knowledge_chunks " +
                        "WHERE id=? AND embedding IS NULL", Integer.class, candidateChunk.getId()))
                .isEqualTo(1);

        assertConflict(() -> publication.publish(
                fixture.document().getId(), fixture.candidate().version(), fixture.publisher().getId()));

        assertThat(jdbc.queryForObject("SELECT current_version FROM dbo.knowledge_documents WHERE id=?",
                Integer.class, fixture.document().getId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT indexing_status FROM dbo.knowledge_documents WHERE id=?",
                String.class, fixture.document().getId())).isEqualTo("READY_TO_PUBLISH");
        assertThat(jdbc.queryForObject("SELECT published_at FROM dbo.knowledge_document_versions " +
                        "WHERE document_id=? AND document_version=2", java.time.LocalDateTime.class,
                fixture.document().getId())).isNull();
        assertThat(jdbc.queryForObject("SELECT published_by_id FROM dbo.knowledge_document_versions " +
                        "WHERE document_id=? AND document_version=2", Long.class,
                fixture.document().getId())).isNull();
        assertThat(chunks.countByDocumentIdAndDocumentVersion(fixture.document().getId(), 1)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT content FROM dbo.knowledge_chunks WHERE id=?",
                String.class, fixture.publishedChunk().getId())).isEqualTo("historical fragment");
    }

    @Test
    void concurrentPublicationAllowsExactlyOneWinner() throws Exception {
        Fixture fixture = readyCandidate();
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Future<Boolean> first = executor.submit(() -> tryPublish(fixture, start));
            Future<Boolean> second = executor.submit(() -> tryPublish(fixture, start));
            start.countDown();
            assertThat(List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        }
        assertThat(jdbc.queryForObject("SELECT current_version FROM dbo.knowledge_documents WHERE id=?",
                Integer.class, fixture.document().getId())).isEqualTo(2);
    }

    @Test
    void concurrentImportAndArchiveSerializeWithPublication() throws Exception {
        Fixture importFixture = readyCandidate();
        CountDownLatch importStart = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Future<Boolean> publishing = executor.submit(() -> tryPublish(importFixture, importStart));
            Future<Integer> importing = executor.submit(() -> {
                importStart.await();
                return lifecycle.begin(importFixture.document().getId(), importFixture.publisher().getId(),
                        null, null, "next.md", "text/markdown", 5,
                        uniqueHash(), ".md").version();
            });
            importStart.countDown();
            boolean publishWon = publishing.get(30, TimeUnit.SECONDS);
            assertThat(importing.get(30, TimeUnit.SECONDS)).isEqualTo(3);
            assertThat(jdbc.queryForObject("SELECT current_version FROM dbo.knowledge_documents WHERE id=?",
                    Integer.class, importFixture.document().getId())).isEqualTo(publishWon ? 2 : 1);
        }

        Fixture archiveFixture = readyCandidate();
        CountDownLatch archiveStart = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Future<Boolean> publishing = executor.submit(() -> tryPublish(archiveFixture, archiveStart));
            Future<?> archiving = executor.submit(() -> {
                archiveStart.await();
                lifecycle.archive(archiveFixture.document().getId());
                return null;
            });
            archiveStart.countDown();
            boolean publishWon = publishing.get(30, TimeUnit.SECONDS);
            archiving.get(30, TimeUnit.SECONDS);
            assertThat(jdbc.queryForObject("SELECT current_version FROM dbo.knowledge_documents WHERE id=?",
                    Integer.class, archiveFixture.document().getId())).isEqualTo(publishWon ? 2 : 1);
            assertThat(jdbc.queryForObject("SELECT archived_at FROM dbo.knowledge_documents WHERE id=?",
                    java.time.LocalDateTime.class, archiveFixture.document().getId())).isNotNull();
        }
    }

    private boolean tryPublish(Fixture fixture, CountDownLatch start) throws InterruptedException {
        start.await();
        try {
            publication.publish(fixture.document().getId(),
                    fixture.candidate().version(), fixture.publisher().getId());
            return true;
        } catch (ResponseStatusException exception) {
            if (exception.getStatusCode() == HttpStatus.CONFLICT) {
                return false;
            }
            throw exception;
        }
    }

    private Fixture readyCandidate() {
        String suffix = UUID.randomUUID().toString();
        User publisher = users.saveAndFlush(new User(
                "publisher-" + suffix + "@assistia.local", "Test", "Publisher", UserRole.TECHNICIAN, "IT"));
        KnowledgeDocument document = documents.saveAndFlush(new KnowledgeDocument(
                "Publication " + suffix, "published source", KnowledgeDocumentCategory.GENERAL, null));
        jdbc.update("UPDATE dbo.knowledge_documents SET current_version=1,indexing_version=1," +
                "indexing_status='INDEXED' WHERE id=?", document.getId());
        KnowledgeChunk publishedChunk = chunks.saveAndFlush(
                new KnowledgeChunk(document, 1, 0, "historical fragment", 3));
        StoredDocument candidate = lifecycle.begin(document.getId(), publisher.getId(), null, null,
                "candidate.md", "text/markdown", 10, uniqueHash(), ".md");
        lifecycle.complete(candidate, List.of(new ExtractedPage(null, "candidate source")),
                List.of(new ChunkDraft(0, "candidate fragment 0", 3, null, null, null),
                        new ChunkDraft(1, "candidate fragment 1", 3, null, null, null)));
        List<KnowledgeChunk> candidateChunks = chunks.findAllByDocumentIdAndDocumentVersionOrderByChunkPosition(
                document.getId(), candidate.version());
        for (KnowledgeChunk chunk : candidateChunks) {
            assertThat(vectors.saveEmbedding(chunk.getId(), document.getId(), candidate.version(),
                    vectorValues(), MODEL, 1536)).isTrue();
        }
        jdbc.update("UPDATE dbo.knowledge_documents SET indexing_status='READY_TO_PUBLISH' WHERE id=?",
                document.getId());
        return new Fixture(document, publisher, candidate, publishedChunk, candidateChunks);
    }

    private void assertConflict(Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOf(ResponseStatusException.class)
                .extracting(exception -> ((ResponseStatusException) exception).getStatusCode())
                .isEqualTo(HttpStatus.CONFLICT);
    }

    private static String uniqueHash() {
        return UUID.randomUUID().toString().replace("-", "").repeat(2);
    }

    private static float[] vectorValues() {
        float[] values = new float[1536];
        Arrays.fill(values, 0.125f);
        return values;
    }

    private record Fixture(
            KnowledgeDocument document,
            User publisher,
            StoredDocument candidate,
            KnowledgeChunk publishedChunk,
            List<KnowledgeChunk> candidateChunks) {
    }
}
