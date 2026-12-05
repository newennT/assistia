CREATE TABLE dbo.outbox_events (
    id UNIQUEIDENTIFIER NOT NULL,
    event_type NVARCHAR(100) NOT NULL,
    aggregate_type NVARCHAR(40) NOT NULL,
    aggregate_id BIGINT NOT NULL,
    payload NVARCHAR(MAX) NOT NULL,
    status NVARCHAR(20) NOT NULL CONSTRAINT df_outbox_events_status DEFAULT 'PENDING',
    attempts INT NOT NULL CONSTRAINT df_outbox_events_attempts DEFAULT 0,
    created_at DATETIME2(7) NOT NULL CONSTRAINT df_outbox_events_created_at DEFAULT SYSUTCDATETIME(),
    next_attempt_at DATETIME2(7) NOT NULL CONSTRAINT df_outbox_events_next_attempt_at DEFAULT SYSUTCDATETIME(),
    locked_until DATETIME2(7) NULL,
    claim_token UNIQUEIDENTIFIER NULL,
    published_at DATETIME2(7) NULL,
    last_error NVARCHAR(1000) NULL,
    CONSTRAINT pk_outbox_events PRIMARY KEY (id),
    CONSTRAINT ck_outbox_events_payload_json CHECK (ISJSON(payload) = 1),
    CONSTRAINT ck_outbox_events_status CHECK (status IN ('PENDING', 'PROCESSING', 'PUBLISHED', 'FAILED')),
    CONSTRAINT ck_outbox_events_attempts CHECK (attempts >= 0)
);

CREATE INDEX idx_outbox_events_pending
    ON dbo.outbox_events (next_attempt_at, created_at, id)
    WHERE status = 'PENDING';

CREATE INDEX idx_outbox_events_processing
    ON dbo.outbox_events (locked_until, created_at, id)
    WHERE status = 'PROCESSING';
