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
