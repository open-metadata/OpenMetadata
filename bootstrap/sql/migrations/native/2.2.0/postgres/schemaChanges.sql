-- Shapes: SHACL node shapes of an ontology, each targeting one class and listing constraints on
-- its properties. They are working content, sealed into releases as SHAPE members.
-- ADR:2026-11-21-ontology-shapes-hold-the-supported-shacl-constraints
CREATE TABLE IF NOT EXISTS ontology_shape_entity (
  id VARCHAR(36) GENERATED ALWAYS AS (json ->> 'id') STORED NOT NULL,
  name VARCHAR(256) GENERATED ALWAYS AS (json ->> 'name') STORED NOT NULL,
  fqnHash VARCHAR(768) NOT NULL,
  json JSONB NOT NULL,
  ontologyId VARCHAR(36) GENERATED ALWAYS AS (json -> 'ontology' ->> 'id') STORED NOT NULL,
  updatedAt BIGINT GENERATED ALWAYS AS ((json ->> 'updatedAt')::bigint) STORED NOT NULL,
  updatedBy VARCHAR(256) GENERATED ALWAYS AS (json ->> 'updatedBy') STORED NOT NULL,
  deleted BOOLEAN GENERATED ALWAYS AS ((json ->> 'deleted')::boolean) STORED,
  PRIMARY KEY (id),
  CONSTRAINT ontology_shape_fqn_hash_unique UNIQUE (fqnHash)
);
CREATE INDEX IF NOT EXISTS ontology_shape_name_index ON ontology_shape_entity (name);
CREATE INDEX IF NOT EXISTS ontology_shape_listing_index ON ontology_shape_entity (ontologyId, deleted, name, id);
CREATE INDEX IF NOT EXISTS ontology_shape_deleted_index ON ontology_shape_entity (deleted);

-- A table binding of an ontology class can say how its table takes part in the class's records:
-- its role, the ordered columns that identify one record, and one row filter. A row written
-- before these columns existed keeps NULL in all three and reads back as an unassigned binding
-- (ADR:2026-11-21-a-table-binding-says-how-its-rows-become-records).
ALTER TABLE ontology_concept_binding
    ADD COLUMN IF NOT EXISTS bindingRole VARCHAR(16),
    ADD COLUMN IF NOT EXISTS subjectKey JSONB,
    ADD COLUMN IF NOT EXISTS rowFilter JSONB;

-- Definitions a person declined to add to an ontology. A later draft that proposes the same
-- definition, with the same content, is matched against these rows. The key is the ontology, the
-- operation type, the SHA-256 of the definition's IRI and the SHA-256 of its canonical content.
-- ADR:2026-11-22-a-declined-definition-is-remembered-by-content
CREATE TABLE IF NOT EXISTS ontology_declined_definition (
  ontologyId VARCHAR(36) NOT NULL,
  operationType VARCHAR(32) COLLATE "C" NOT NULL,
  iri TEXT COLLATE "C" NOT NULL,
  iriHash CHAR(64) COLLATE "C" NOT NULL,
  payloadDigest CHAR(64) COLLATE "C" NOT NULL,
  declinedBy VARCHAR(256) NOT NULL,
  declinedAt BIGINT NOT NULL,
  reason TEXT,
  changeSetId VARCHAR(36) NOT NULL,
  operationId VARCHAR(36) NOT NULL,
  PRIMARY KEY (ontologyId, operationType, iriHash, payloadDigest)
);

CREATE INDEX IF NOT EXISTS ontology_declined_definition_listing_index
  ON ontology_declined_definition (ontologyId, declinedAt);

-- Generated tests and the suggestion tasks that propose a test case are looked up by the class
-- that generated them. The class is a stored column of its own, filled from the JSON of every
-- existing row, so each lookup reads an index instead of every row. A value a column cannot read
-- (a class id that is not 36 characters, a proposal that is not JSON) leaves it NULL and never
-- fails the write.
-- ADR:2026-12-05-the-lookups-of-generated-tests-and-their-tasks-use-an-index
ALTER TABLE test_case
  ADD COLUMN IF NOT EXISTS generatedbyclassid VARCHAR(36)
    GENERATED ALWAYS AS (
      CASE WHEN char_length(json -> 'generatedBy' -> 'class' ->> 'id') = 36
        THEN json -> 'generatedBy' -> 'class' ->> 'id'
      END
    ) STORED;

CREATE INDEX IF NOT EXISTS idx_test_case_generated_by_class
  ON test_case (generatedbyclassid) WHERE generatedbyclassid IS NOT NULL;

-- A task that proposes a test case carries a test case proposal, written as JSON text, in its
-- payload. A generated column cannot catch a cast error, so the function does: it drops the
-- escape of a NUL character, which jsonb refuses, reads the class, and returns NULL for text
-- that is not JSON or a class id that is not 36 characters.
CREATE OR REPLACE FUNCTION test_case_proposal_class_id(proposal text) RETURNS varchar(36)
LANGUAGE plpgsql IMMUTABLE AS $$
DECLARE
  class_id text;
BEGIN
  class_id := replace(proposal, '\u0000', '')::jsonb -> 'generatedBy' -> 'class' ->> 'id';
  RETURN CASE WHEN char_length(class_id) = 36 THEN class_id END;
EXCEPTION WHEN others THEN
  RETURN NULL;
END
$$;

ALTER TABLE task_entity
  ADD COLUMN IF NOT EXISTS testcaseclassid VARCHAR(36)
    GENERATED ALWAYS AS (
      CASE WHEN json -> 'payload' ->> 'suggestionType' = 'TestCase'
        THEN test_case_proposal_class_id(json -> 'payload' ->> 'suggestedValue')
      END
    ) STORED;

CREATE INDEX IF NOT EXISTS idx_task_test_case_class
  ON task_entity (testcaseclassid) WHERE testcaseclassid IS NOT NULL;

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
-- default, so adding it changes only the catalog; an event stored before it keeps NULL and is
-- measured the way every read measured events before.
ALTER TABLE change_event ADD COLUMN IF NOT EXISTS bytes INTEGER;

-- A consumer's read by type walks one entity type in offset order. This index replaces the one on
-- the entity type alone. Built CONCURRENTLY so the upgrade takes no write lock on change_event.
-- An interrupted build leaves an INVALID index, which IF NOT EXISTS skips when the upgrade runs
-- again. The block after each build then drops it and builds it again in one transaction, as
-- 1.12.9 does: that takes a write lock on change_event for the build, which only a rerun after an
-- interrupted upgrade pays. The old index goes only once the new one is valid.
CREATE INDEX CONCURRENTLY IF NOT EXISTS change_event_type_offset ON change_event (entityType, "offset");
DO $$
BEGIN
  IF EXISTS (
    SELECT 1 FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid
    WHERE c.relname = 'change_event_type_offset' AND i.indrelid = 'change_event'::regclass AND NOT i.indisvalid
  ) THEN
    DROP INDEX change_event_type_offset;
    CREATE INDEX change_event_type_offset ON change_event (entityType, "offset");
  END IF;
END $$;
DROP INDEX CONCURRENTLY IF EXISTS change_event_entity_type_index;

-- The scan reads the offset, entity type, time and size of new events from this index alone.
CREATE INDEX CONCURRENTLY IF NOT EXISTS change_event_scan ON change_event ("offset") INCLUDE (entityType, eventTime, bytes);
DO $$
BEGIN
  IF EXISTS (
    SELECT 1 FROM pg_index i JOIN pg_class c ON c.oid = i.indexrelid
    WHERE c.relname = 'change_event_scan' AND i.indrelid = 'change_event'::regclass AND NOT i.indisvalid
  ) THEN
    DROP INDEX change_event_scan;
    CREATE INDEX change_event_scan ON change_event ("offset") INCLUDE (entityType, eventTime, bytes);
  END IF;
END $$;

-- Which alerts are switched on, and when each last changed, read without loading their JSON.
ALTER TABLE event_subscription_entity
  ADD COLUMN IF NOT EXISTS enabled BOOLEAN
    GENERATED ALWAYS AS (COALESCE((json ->> 'enabled')::boolean, true)) STORED;
ALTER TABLE event_subscription_entity
  ADD COLUMN IF NOT EXISTS updatedAt BIGINT
    GENERATED ALWAYS AS ((json ->> 'updatedAt')::bigint) STORED;
CREATE INDEX IF NOT EXISTS idx_event_subscription_enabled
  ON event_subscription_entity (enabled, id, updatedAt);
-- End of change event consumers.

-- Governance workflow starts (ADR:2026-12-09-a-workflow-run-starts-once-per-event).
-- One row per run, inserted before the run starts; the run id is derived from the event and the
-- workflow, and is the run's Flowable business key.
CREATE TABLE IF NOT EXISTS workflow_start (
  runId VARCHAR(36) NOT NULL PRIMARY KEY,
  workflowKey VARCHAR(256) NOT NULL,
  entityId VARCHAR(36) NOT NULL,
  createdAt BIGINT NOT NULL
);

-- Starts that failed their quick retries, retried with backoff; an entity's later starts wait
-- behind its oldest here.
CREATE TABLE IF NOT EXISTS workflow_pending_start (
  runId VARCHAR(36) NOT NULL PRIMARY KEY,
  workflowKey VARCHAR(256) NOT NULL,
  entityId VARCHAR(36) NOT NULL,
  eventOffset BIGINT NOT NULL,
  attempts INT NOT NULL,
  nextAttemptAt BIGINT NOT NULL,
  status VARCHAR(16) NOT NULL,
  lastError TEXT,
  variables JSONB NOT NULL
);
CREATE INDEX IF NOT EXISTS workflow_pending_start_due ON workflow_pending_start (status, nextAttemptAt);
CREATE INDEX IF NOT EXISTS workflow_pending_start_entity ON workflow_pending_start (entityId, eventOffset);
-- End of governance workflow starts.
