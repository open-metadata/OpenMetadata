-- Open periods are a compact projection of incident history, retained with their incident.
CREATE TABLE IF NOT EXISTS test_case_incident_open_interval (
    stateId varchar(36) NOT NULL,
    openedAt bigint NOT NULL,
    closedAt bigint DEFAULT NULL,
    PRIMARY KEY (stateId, openedAt),
    CONSTRAINT fk_tcioi_incident FOREIGN KEY (stateId)
        REFERENCES test_case_incident (stateId) ON DELETE CASCADE,
    CONSTRAINT chk_tcioi_bounds CHECK (closedAt IS NULL OR closedAt > openedAt)
);

ALTER TABLE test_case
    ALTER COLUMN entityFQN TYPE TEXT,
    ALTER COLUMN entityLink TYPE TEXT;

ALTER TABLE test_case ADD COLUMN IF NOT EXISTS incidentTableFqn VARCHAR(3072)
    GENERATED ALWAYS AS (TRIM(TRAILING '>' FROM SPLIT_PART(json->>'entityLink', '::', 3))) STORED;

-- Large CSV import uploads and results, gzip+base64 in 4 MB slices so no single row comes near
-- the statement size limits. Keyed by a payload id written before its job, so a worker never
-- claims a job whose upload is still being stored.
CREATE TABLE IF NOT EXISTS background_job_payload (
    payloadId character varying(36) NOT NULL,
    chunkIndex integer NOT NULL,
    createdAt bigint NOT NULL,
    chunk text NOT NULL,
    PRIMARY KEY (payloadId, chunkIndex)
);
CREATE INDEX IF NOT EXISTS idx_background_job_payload_created_at
    ON background_job_payload (createdAt);
