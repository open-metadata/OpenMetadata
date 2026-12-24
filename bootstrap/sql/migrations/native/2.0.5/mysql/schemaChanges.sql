-- The 2.0.5 data migration saves entities through platform code that reads these tables, and it runs
-- before the 2.1.0 and 2.1.2 SQL that introduced them. Keep the statements identical to theirs.
-- ADR:2026-12-24-tables-an-older-data-migration-reads-are-created-in-its-own-sql
CREATE TABLE IF NOT EXISTS custom_property_reference (
    id VARCHAR(36) NOT NULL,
    columnKey VARCHAR(512) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT '',
    propertyName VARCHAR(256) NOT NULL,
    targetId VARCHAR(36) NOT NULL,
    holderType VARCHAR(256) NOT NULL,
    targetType VARCHAR(256) NOT NULL,
    position INT NOT NULL,
    json JSON NOT NULL,
    PRIMARY KEY (id, columnKey, propertyName, targetId),
    INDEX custom_property_reference_target (targetId),
    INDEX custom_property_reference_property (holderType, propertyName)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
CREATE TABLE IF NOT EXISTS pipeline_status_time_series (
  pipelineId VARCHAR(36) NOT NULL,
  json JSON NOT NULL,
  timestamp BIGINT GENERATED ALWAYS AS (json_unquote(json_extract(json, '$.timestamp'))) STORED NOT NULL,
  runStartTime BIGINT GENERATED ALWAYS AS (COALESCE(json_unquote(json_extract(json, '$.startTime')), json_unquote(json_extract(json, '$.timestamp')))) STORED NOT NULL,
  executionStatus VARCHAR(32) GENERATED ALWAYS AS (json_unquote(json_extract(json, '$.executionStatus'))) STORED NOT NULL,
  PRIMARY KEY (pipelineId, timestamp),
  KEY idx_pipeline_status_run_order (pipelineId, runStartTime, timestamp),
  KEY idx_pipeline_status_run_start (runStartTime)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
