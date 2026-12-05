IF COL_LENGTH('dbo.ai_analyses', 'integration_idempotency_key') IS NULL
BEGIN
    ALTER TABLE dbo.ai_analyses
        ADD integration_idempotency_key NVARCHAR(128) NULL;
END;

IF NOT EXISTS (
    SELECT 1
    FROM sys.indexes
    WHERE name = 'ux_ai_analyses_integration_idempotency'
      AND object_id = OBJECT_ID('dbo.ai_analyses')
)
BEGIN
    CREATE UNIQUE INDEX ux_ai_analyses_integration_idempotency
        ON dbo.ai_analyses(ticket_id, integration_idempotency_key)
        WHERE integration_idempotency_key IS NOT NULL;
END;
