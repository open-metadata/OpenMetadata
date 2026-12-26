-- The 2.0.5 data migration saves entities through platform code that reads these tables, and it runs
-- before the 2.1.0 and 2.1.2 SQL that introduced them. Keep the statements identical to theirs.
-- ADR:2026-12-24-tables-an-older-data-migration-reads-are-created-in-its-own-sql
CREATE TABLE IF NOT EXISTS custom_property_reference (
    id VARCHAR(36) NOT NULL,
    columnKey VARCHAR(512) NOT NULL DEFAULT '',
    propertyName VARCHAR(256) NOT NULL,
    targetId VARCHAR(36) NOT NULL,
    holderType VARCHAR(256) NOT NULL,
    targetType VARCHAR(256) NOT NULL,
    position INT NOT NULL,
    json JSONB NOT NULL,
    PRIMARY KEY (id, columnKey, propertyName, targetId)
);
CREATE INDEX IF NOT EXISTS custom_property_reference_target ON custom_property_reference (targetId);
CREATE INDEX IF NOT EXISTS custom_property_reference_property
  ON custom_property_reference (holderType, propertyName);
CREATE TABLE IF NOT EXISTS pipeline_status_time_series (
  pipelineId VARCHAR(36) NOT NULL,
  json JSONB NOT NULL,
  timestamp BIGINT GENERATED ALWAYS AS ((json ->> 'timestamp')::bigint) STORED NOT NULL,
  runStartTime BIGINT GENERATED ALWAYS AS (COALESCE((json ->> 'startTime')::bigint, (json ->> 'timestamp')::bigint)) STORED NOT NULL,
  executionStatus VARCHAR(32) GENERATED ALWAYS AS (json ->> 'executionStatus') STORED NOT NULL,
  PRIMARY KEY (pipelineId, timestamp)
);
CREATE INDEX IF NOT EXISTS idx_pipeline_status_run_order ON pipeline_status_time_series (pipelineId, runStartTime, timestamp);
CREATE INDEX IF NOT EXISTS idx_pipeline_status_run_start ON pipeline_status_time_series (runStartTime);
