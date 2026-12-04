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
