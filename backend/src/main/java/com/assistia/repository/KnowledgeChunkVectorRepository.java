package com.assistia.repository;

import microsoft.sql.Vector;
import microsoft.sql.Vector.VectorDimensionType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

@Repository
public class KnowledgeChunkVectorRepository {
    private static final String FIND_CHUNKS = """
            SELECT id, chunk_position, content, embedding, embedding_model, embedding_dimension
            FROM dbo.knowledge_chunks
            WHERE document_id = ? AND document_version = ?
            ORDER BY chunk_position
            """;

    private static final String UPDATE_EMBEDDING = """
            UPDATE dbo.knowledge_chunks
            SET embedding = ?, embedding_model = ?, embedding_dimension = ?, updated_at = SYSUTCDATETIME()
            WHERE id = ? AND document_id = ? AND document_version = ?
              AND embedding IS NULL AND embedding_model IS NULL AND embedding_dimension IS NULL
            """;

    private static final String SEARCH_CHUNKS = """
            SELECT TOP (?)
                   d.id AS document_id,
                   d.title AS document_title,
                   d.category AS document_category,
                   d.source_reference,
                   v.document_version,
                   v.original_filename,
                   c.id AS chunk_id,
                   c.chunk_position,
                   c.content,
                   c.source_page,
                   c.source_start_offset,
                   c.source_end_offset,
                   VECTOR_DISTANCE('cosine', c.embedding, ?) AS cosine_distance
            FROM dbo.knowledge_chunks c
            JOIN dbo.knowledge_documents d
              ON d.id = c.document_id
            JOIN dbo.knowledge_document_versions v
              ON v.document_id = c.document_id
             AND v.document_version = c.document_version
            WHERE d.archived_at IS NULL
              AND d.current_version = c.document_version
              AND d.indexing_status = 'INDEXED'
              AND c.embedding IS NOT NULL
              AND c.embedding_model = ?
              AND c.embedding_dimension = ?
            """;

    private static final String SEARCH_ORDER = """
            ORDER BY cosine_distance ASC, d.id ASC, c.chunk_position ASC
            """;

    private final JdbcTemplate jdbc;

    public KnowledgeChunkVectorRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<ChunkVector> findByDocumentAndVersion(Long documentId, Integer version) {
        return jdbc.query(FIND_CHUNKS, (result, rowNumber) -> map(result), documentId, version);
    }

    public List<KnowledgeChunkSearchResult> search(
            float[] queryValues, int limit, String model, int dimensions) {
        return search(queryValues, limit, model, dimensions, null);
    }

    public List<KnowledgeChunkSearchResult> searchWithinSourceReference(
            float[] queryValues, int limit, String model, int dimensions, String sourceReference) {
        if (sourceReference == null || sourceReference.isBlank()) {
            throw new IllegalArgumentException("Source reference must not be blank.");
        }
        return search(queryValues, limit, model, dimensions, sourceReference);
    }

    private List<KnowledgeChunkSearchResult> search(
            float[] queryValues, int limit, String model, int dimensions, String sourceReference) {
        Vector queryVector = toSqlVector(queryValues, dimensions);
        String sql = SEARCH_CHUNKS
                + (sourceReference == null ? "" : " AND d.source_reference = ?\n")
                + SEARCH_ORDER;
        return jdbc.query(connection -> {
            PreparedStatement statement = connection.prepareStatement(sql);
            statement.setInt(1, limit);
            statement.setObject(2, queryVector, microsoft.sql.Types.VECTOR);
            statement.setNString(3, model);
            statement.setInt(4, dimensions);
            if (sourceReference != null) {
                statement.setNString(5, sourceReference);
            }
            return statement;
        }, (result, rowNumber) -> new KnowledgeChunkSearchResult(
                result.getLong("document_id"),
                result.getNString("document_title"),
                result.getString("document_category"),
                result.getNString("source_reference"),
                result.getInt("document_version"),
                result.getNString("original_filename"),
                result.getLong("chunk_id"),
                result.getInt("chunk_position"),
                result.getNString("content"),
                (Integer) result.getObject("source_page"),
                (Long) result.getObject("source_start_offset"),
                (Long) result.getObject("source_end_offset"),
                result.getDouble("cosine_distance")));
    }

    public boolean saveEmbedding(
            Long chunkId, Long documentId, Integer version, float[] values, String model, int dimensions) {
        Vector vector = toSqlVector(values, dimensions);
        int updated = jdbc.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(UPDATE_EMBEDDING);
            statement.setObject(1, vector, microsoft.sql.Types.VECTOR);
            statement.setNString(2, model);
            statement.setInt(3, dimensions);
            statement.setLong(4, chunkId);
            statement.setLong(5, documentId);
            statement.setInt(6, version);
            return statement;
        });
        return updated == 1;
    }

    private static ChunkVector map(ResultSet result) throws SQLException {
        Vector vector = result.getObject("embedding", Vector.class);
        if (result.wasNull() || vector == null || vector.getData() == null) {
            vector = null;
        }
        return new ChunkVector(
                result.getLong("id"),
                result.getInt("chunk_position"),
                result.getNString("content"),
                vector,
                result.getNString("embedding_model"),
                (Integer) result.getObject("embedding_dimension"));
    }

    private static Vector toSqlVector(float[] values, int dimensions) {
        if (values == null || values.length != dimensions || dimensions != 1536) {
            throw new IllegalArgumentException("Embedding has an unexpected dimension.");
        }
        Float[] boxed = new Float[values.length];
        for (int i = 0; i < values.length; i++) {
            if (!Float.isFinite(values[i])) {
                throw new IllegalArgumentException("Embedding contains a non-finite value.");
            }
            boxed[i] = values[i];
        }
        return new Vector(values.length, VectorDimensionType.FLOAT32, boxed);
    }

    public record ChunkVector(
            long id,
            int position,
            String content,
            Vector vector,
            String model,
            Integer dimension) {
    }

    public record KnowledgeChunkSearchResult(
            long documentId,
            String documentTitle,
            String documentCategory,
            String sourceReference,
            int documentVersion,
            String originalFilename,
            long chunkId,
            int chunkPosition,
            String content,
            Integer sourcePage,
            Long sourceStartOffset,
            Long sourceEndOffset,
            double cosineDistance) {
    }
}
