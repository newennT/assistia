ALTER TABLE dbo.knowledge_document_versions
    ADD expected_chunk_count INT NULL,
        published_at DATETIME2 NULL,
        published_by_id BIGINT NULL;

EXEC('ALTER TABLE dbo.knowledge_document_versions
    ADD CONSTRAINT ck_kdv_expected_chunk_count
    CHECK (expected_chunk_count IS NULL OR expected_chunk_count > 0)');

EXEC('ALTER TABLE dbo.knowledge_document_versions
    ADD CONSTRAINT fk_kdv_published_by
    FOREIGN KEY (published_by_id) REFERENCES dbo.users(id)');
