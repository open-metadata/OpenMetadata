-- Open periods are a compact projection of incident history, retained with their incident.
CREATE TABLE IF NOT EXISTS test_case_incident_open_interval (
    stateId varchar(36) NOT NULL,
    openedAt bigint unsigned NOT NULL,
    closedAt bigint unsigned DEFAULT NULL,
    PRIMARY KEY (stateId, openedAt),
    CONSTRAINT fk_tcioi_incident FOREIGN KEY (stateId)
        REFERENCES test_case_incident (stateId) ON DELETE CASCADE,
    CONSTRAINT chk_tcioi_bounds CHECK (closedAt IS NULL OR closedAt > openedAt)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- The link includes field paths and delimiters in addition to the table name.
ALTER TABLE test_case
    MODIFY COLUMN entityFQN TEXT GENERATED ALWAYS AS (json ->> '$.entityFQN') VIRTUAL NOT NULL,
    MODIFY COLUMN entityLink TEXT GENERATED ALWAYS AS (json ->> '$.entityLink') STORED NOT NULL;

ALTER TABLE test_case ADD COLUMN incidentTableFqn VARCHAR(3072)
    GENERATED ALWAYS AS (TRIM(TRAILING '>' FROM SUBSTRING_INDEX(SUBSTRING_INDEX(entityLink, '::', 3), '::', -1))) VIRTUAL;

CREATE INDEX idx_test_case_incident_grouping ON test_case (incidentTableFqn(512), deleted, id, fqnHash);

-- Large CSV import uploads and results, gzip+base64 in 4 MB slices so no single row comes near
-- max_allowed_packet. Keyed by a payload id written before its job, so a worker never claims a
-- job whose upload is still being stored.
CREATE TABLE IF NOT EXISTS background_job_payload (
    payloadId varchar(36) NOT NULL,
    chunkIndex int NOT NULL,
    createdAt bigint unsigned NOT NULL,
    chunk longtext NOT NULL,
    PRIMARY KEY (payloadId, chunkIndex),
    KEY idx_background_job_payload_created_at (createdAt)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
