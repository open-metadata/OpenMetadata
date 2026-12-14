-- Shapes: SHACL node shapes of an ontology, each targeting one class and listing constraints on
-- its properties. They are working content, sealed into releases as SHAPE members.
-- ADR:2026-11-21-ontology-shapes-hold-the-supported-shacl-constraints
CREATE TABLE IF NOT EXISTS ontology_shape_entity (
  id varchar(36) GENERATED ALWAYS AS (json_unquote(json_extract(json, '$.id'))) STORED NOT NULL,
  name varchar(256) GENERATED ALWAYS AS (json_unquote(json_extract(json, '$.name'))) STORED NOT NULL,
  fqnHash varchar(768) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  json json NOT NULL,
  ontologyId varchar(36) GENERATED ALWAYS AS (json_unquote(json_extract(json, '$.ontology.id'))) STORED NOT NULL,
  updatedAt bigint unsigned GENERATED ALWAYS AS (json_unquote(json_extract(json, '$.updatedAt'))) STORED NOT NULL,
  updatedBy varchar(256) GENERATED ALWAYS AS (json_unquote(json_extract(json, '$.updatedBy'))) STORED NOT NULL,
  deleted tinyint(1) GENERATED ALWAYS AS (json_extract(json, '$.deleted')) STORED,
  PRIMARY KEY (id),
  UNIQUE KEY ontology_shape_fqn_hash_unique (fqnHash),
  KEY ontology_shape_name_index (name),
  KEY ontology_shape_listing_index (ontologyId, deleted, name, id),
  KEY ontology_shape_deleted_index (deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- A table binding of an ontology class can say how its table takes part in the class's records:
-- its role, the ordered columns that identify one record, and one row filter. A row written
-- before these columns existed keeps NULL in all three and reads back as an unassigned binding
-- (ADR:2026-11-21-a-table-binding-says-how-its-rows-become-records).
SET @ontology_concept_binding_role_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1
      FROM information_schema.columns
      WHERE table_schema = DATABASE()
        AND table_name = 'ontology_concept_binding'
        AND column_name = 'bindingRole'
    ),
    'SELECT 1',
    'ALTER TABLE ontology_concept_binding ADD COLUMN bindingRole VARCHAR(16) NULL, ADD COLUMN subjectKey JSON NULL, ADD COLUMN rowFilter JSON NULL'
  )
);
PREPARE ontology_concept_binding_role_stmt FROM @ontology_concept_binding_role_ddl;
EXECUTE ontology_concept_binding_role_stmt;
DEALLOCATE PREPARE ontology_concept_binding_role_stmt;

-- Definitions a person declined to add to an ontology. A later draft that proposes the same
-- definition, with the same content, is matched against these rows. The key is the ontology, the
-- operation type, the SHA-256 of the definition's IRI and the SHA-256 of its canonical content.
-- ADR:2026-11-22-a-declined-definition-is-remembered-by-content
CREATE TABLE IF NOT EXISTS ontology_declined_definition (
  ontologyId VARCHAR(36) NOT NULL,
  operationType VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  iri TEXT CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
  iriHash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  payloadDigest CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  declinedBy VARCHAR(256) NOT NULL,
  declinedAt BIGINT NOT NULL,
  reason TEXT NULL,
  changeSetId VARCHAR(36) NOT NULL,
  operationId VARCHAR(36) NOT NULL,
  PRIMARY KEY (ontologyId, operationType, iriHash, payloadDigest),
  KEY ontology_declined_definition_listing_index (ontologyId, declinedAt)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Generated tests and the suggestion tasks that propose a test case are looked up by the class
-- that generated them. The class is a stored column of its own, filled from the JSON of every
-- existing row, so each lookup reads an index instead of every row.
-- ADR:2026-12-05-the-lookups-of-generated-tests-and-their-tasks-use-an-index
SET @test_case_generated_by_class_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1
      FROM information_schema.columns
      WHERE table_schema = DATABASE()
        AND table_name = 'test_case'
        AND column_name = 'generatedByClassId'
    ),
    'SELECT 1',
    'ALTER TABLE test_case ADD COLUMN generatedByClassId VARCHAR(36) GENERATED ALWAYS AS (CASE WHEN char_length(json_unquote(json_extract(`json`, _utf8mb4''$.generatedBy.class.id''))) = 36 THEN json_unquote(json_extract(`json`, _utf8mb4''$.generatedBy.class.id'')) END) STORED NULL'
  )
);
PREPARE test_case_generated_by_class_stmt FROM @test_case_generated_by_class_ddl;
EXECUTE test_case_generated_by_class_stmt;
DEALLOCATE PREPARE test_case_generated_by_class_stmt;

SET @test_case_generated_by_class_idx_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1
      FROM information_schema.statistics
      WHERE table_schema = DATABASE()
        AND table_name = 'test_case'
        AND index_name = 'idx_test_case_generated_by_class'
    ),
    'SELECT 1',
    'ALTER TABLE test_case ADD KEY idx_test_case_generated_by_class (generatedByClassId)'
  )
);
PREPARE test_case_generated_by_class_idx_stmt FROM @test_case_generated_by_class_idx_ddl;
EXECUTE test_case_generated_by_class_idx_stmt;
DEALLOCATE PREPARE test_case_generated_by_class_idx_stmt;

-- A task that proposes a test case carries a test case proposal, written as JSON text, in its
-- payload. The column holds the class that generated the proposal, and stays NULL for every other
-- task, for a payload that is not JSON and for a class id that is not 36 characters.
SET @task_entity_test_case_class_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1
      FROM information_schema.columns
      WHERE table_schema = DATABASE()
        AND table_name = 'task_entity'
        AND column_name = 'testCaseClassId'
    ),
    'SELECT 1',
    'ALTER TABLE task_entity ADD COLUMN testCaseClassId VARCHAR(36) GENERATED ALWAYS AS (CASE WHEN json_unquote(json_extract(`json`, _utf8mb4''$.payload.suggestionType'')) = ''TestCase'' AND json_valid(json_unquote(json_extract(`json`, _utf8mb4''$.payload.suggestedValue''))) AND char_length(json_unquote(json_extract(CAST(json_unquote(json_extract(`json`, _utf8mb4''$.payload.suggestedValue'')) AS JSON), _utf8mb4''$.generatedBy.class.id''))) = 36 THEN json_unquote(json_extract(CAST(json_unquote(json_extract(`json`, _utf8mb4''$.payload.suggestedValue'')) AS JSON), _utf8mb4''$.generatedBy.class.id'')) END) STORED NULL'
  )
);
PREPARE task_entity_test_case_class_stmt FROM @task_entity_test_case_class_ddl;
EXECUTE task_entity_test_case_class_stmt;
DEALLOCATE PREPARE task_entity_test_case_class_stmt;

SET @task_entity_test_case_class_idx_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1
      FROM information_schema.statistics
      WHERE table_schema = DATABASE()
        AND table_name = 'task_entity'
        AND index_name = 'idx_task_test_case_class'
    ),
    'SELECT 1',
    'ALTER TABLE task_entity ADD KEY idx_task_test_case_class (testCaseClassId)'
  )
);
PREPARE task_entity_test_case_class_idx_stmt FROM @task_entity_test_case_class_idx_ddl;
EXECUTE task_entity_test_case_class_idx_stmt;
DEALLOCATE PREPARE task_entity_test_case_class_idx_stmt;

-- Change event consumers (ADR:2026-12-09-a-change-event-consumer-is-owned-by-a-lease-per-turn).
-- One claim row per consumer: the lease of the turn running it, with its token and its expiry on
-- the database's clock, when and on which server its last turn ended, and whether an operator
-- paused it. Positions stay in change_event_consumers.
CREATE TABLE IF NOT EXISTS consumer_claim (
  consumerKey VARCHAR(256) NOT NULL,
  token VARCHAR(36) NULL,
  leaseUntil BIGINT NULL,
  lastTurnEndedAt BIGINT NULL,
  lastTurnBy VARCHAR(256) NULL,
  paused BOOLEAN NOT NULL DEFAULT FALSE,
  PRIMARY KEY (consumerKey)
);

-- Each event's size, set when it is stored, so a read's byte budget needs no JSON. Nullable with no
-- default, which MySQL 8 adds in place; an event stored before it keeps NULL and is measured the
-- way every read measured events before.
SET @change_event_bytes_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1 FROM information_schema.columns
      WHERE table_schema = DATABASE() AND table_name = 'change_event' AND column_name = 'bytes'
    ),
    'SELECT 1',
    'ALTER TABLE change_event ADD COLUMN bytes INT NULL'
  )
);
PREPARE change_event_bytes_stmt FROM @change_event_bytes_ddl;
EXECUTE change_event_bytes_stmt;
DEALLOCATE PREPARE change_event_bytes_stmt;

-- The scan reads the offset, entity type, time and size of new events from this index alone. A
-- consumer's read by type uses entity_type_index, which already carries the offset.
SET @change_event_scan_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1 FROM information_schema.statistics
      WHERE table_schema = DATABASE() AND table_name = 'change_event'
        AND index_name = 'change_event_scan'
    ),
    'SELECT 1',
    'CREATE INDEX change_event_scan ON change_event (`offset`, entityType, eventTime, bytes)'
  )
);
PREPARE change_event_scan_stmt FROM @change_event_scan_ddl;
EXECUTE change_event_scan_stmt;
DEALLOCATE PREPARE change_event_scan_stmt;

-- Which alerts are switched on, and when each last changed, read without loading their JSON.
SET @event_subscription_enabled_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1 FROM information_schema.columns
      WHERE table_schema = DATABASE() AND table_name = 'event_subscription_entity'
        AND column_name = 'enabled'
    ),
    'SELECT 1',
    'ALTER TABLE event_subscription_entity ADD COLUMN enabled BOOLEAN GENERATED ALWAYS AS (COALESCE(json_unquote(json_extract(json, ''$.enabled'')), ''true'') <> ''false'') VIRTUAL, ADD COLUMN updatedAt BIGINT GENERATED ALWAYS AS (json_unquote(json_extract(json, ''$.updatedAt''))) VIRTUAL'
  )
);
PREPARE event_subscription_enabled_stmt FROM @event_subscription_enabled_ddl;
EXECUTE event_subscription_enabled_stmt;
DEALLOCATE PREPARE event_subscription_enabled_stmt;

SET @event_subscription_enabled_idx_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1 FROM information_schema.statistics
      WHERE table_schema = DATABASE() AND table_name = 'event_subscription_entity'
        AND index_name = 'idx_event_subscription_enabled'
    ),
    'SELECT 1',
    'CREATE INDEX idx_event_subscription_enabled ON event_subscription_entity (enabled, id, updatedAt)'
  )
);
PREPARE event_subscription_enabled_idx_stmt FROM @event_subscription_enabled_idx_ddl;
EXECUTE event_subscription_enabled_idx_stmt;
DEALLOCATE PREPARE event_subscription_enabled_idx_stmt;
-- End of change event consumers.

-- Governance workflow starts (ADR:2026-12-09-a-workflow-run-starts-once-per-event).
-- One row per run, inserted before the run starts; the run id is derived from the event and the
-- workflow, and is the run's Flowable business key.
CREATE TABLE IF NOT EXISTS workflow_start (
  runId VARCHAR(36) NOT NULL,
  workflowKey VARCHAR(256) NOT NULL,
  entityId VARCHAR(36) NOT NULL,
  createdAt BIGINT NOT NULL,
  PRIMARY KEY (runId)
);

-- Starts that failed their quick retries, retried with backoff; an entity's later starts wait
-- behind its oldest here.
CREATE TABLE IF NOT EXISTS workflow_pending_start (
  runId VARCHAR(36) NOT NULL,
  workflowKey VARCHAR(256) NOT NULL,
  entityId VARCHAR(36) NOT NULL,
  eventOffset BIGINT NOT NULL,
  attempts INT NOT NULL,
  nextAttemptAt BIGINT NOT NULL,
  status VARCHAR(16) NOT NULL,
  lastError TEXT,
  variables JSON NOT NULL,
  PRIMARY KEY (runId),
  INDEX pending_due (status, nextAttemptAt),
  INDEX pending_entity (entityId, eventOffset)
);
-- End of governance workflow starts.
