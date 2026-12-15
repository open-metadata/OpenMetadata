-- Pipeline runs move out of entity_extension_time_series into their own table, keyed by the
-- pipeline's id. The v212 Java data migration moves the existing runs
-- (ADR:2026-12-11-each-time-series-kind-has-its-own-table-and-contract,
-- ADR:2026-12-10-pipeline-runs-are-ordered-by-their-start-time).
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
