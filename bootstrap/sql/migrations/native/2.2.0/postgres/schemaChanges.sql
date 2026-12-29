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

-- Early OSS registry builds used ai_skill_entity with fqnHash. Studio owns the
-- same name with nameHash. Move only the OSS table, including its keys and rows.
-- To roll back that OSS upgrade, stop writers and run:
-- ALTER TABLE ai_registry_skill_entity RENAME TO ai_skill_entity;
-- Rename it forward before re-upgrading if the migration is already recorded.
DO $$
BEGIN
    IF EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = current_schema() AND table_name = 'ai_skill_entity'
        AND column_name = 'fqnhash'
    ) AND NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = current_schema() AND table_name = 'ai_skill_entity'
        AND column_name = 'namehash'
    ) THEN
        ALTER TABLE ai_skill_entity RENAME TO ai_registry_skill_entity;
        ALTER INDEX IF EXISTS ai_skill_name_index RENAME TO ai_registry_skill_name_index;
        ALTER INDEX IF EXISTS ai_skill_deleted_index RENAME TO ai_registry_skill_deleted_index;
    END IF;
END $$;

CREATE TABLE IF NOT EXISTS ai_registry_skill_entity (
    id VARCHAR(36) GENERATED ALWAYS AS (json->>'id') STORED NOT NULL,
    name VARCHAR(256) GENERATED ALWAYS AS (json->>'name') STORED NOT NULL,
    fqnHash VARCHAR(768) NOT NULL,
    json JSONB NOT NULL,
    updatedAt BIGINT GENERATED ALWAYS AS ((json->>'updatedAt')::bigint) STORED NOT NULL,
    updatedBy VARCHAR(256) GENERATED ALWAYS AS (json->>'updatedBy') STORED NOT NULL,
    impersonatedBy VARCHAR(256) GENERATED ALWAYS AS (json->>'impersonatedBy') STORED,
    deleted BOOLEAN GENERATED ALWAYS AS ((json->>'deleted')::boolean) STORED,
    PRIMARY KEY (id),
    UNIQUE (fqnHash)
);

CREATE INDEX IF NOT EXISTS ai_registry_skill_name_index ON ai_registry_skill_entity(name);
CREATE INDEX IF NOT EXISTS ai_registry_skill_deleted_index ON ai_registry_skill_entity(deleted);

COMMENT ON TABLE ai_registry_skill_entity IS 'AI Registry Skill entities';

-- The display-name sort key of the entity lists (displayNameSort column and index on MySQL, an
-- expression index on PostgreSQL) is added by the v220 Java data migration
-- (migration/utils/v220/DisplayNameSortKeys), per
-- ADR:2026-10-22-guarded-index-ddl-runs-from-a-java-data-migration.

-- The lane of a queued live graph write. A team's membership edges, and the deletes of teams and
-- users that remove them, are drained ahead of other queued writes. The column is nullable with no
-- default: a row queued before this migration, or by an older server, has no lane, and no
-- membership write is drained ahead of it.
-- ADR:2026-12-22-team-membership-graph-writes-have-their-own-lane
ALTER TABLE rdf_live_write_queue ADD COLUMN IF NOT EXISTS lane SMALLINT;
CREATE INDEX IF NOT EXISTS idx_rdf_live_write_queue_lane ON rdf_live_write_queue (lane, id);

-- Unpublished text of an entity, one row each. The entity keeps its published text until the draft
-- is published, so readers, search and agents never see a draft. `revision` changes with every save.
-- ADR:2026-12-24-article-text-is-drafted-and-reviewed-beside-the-article
CREATE TABLE IF NOT EXISTS content_draft (
  entityId VARCHAR(36) NOT NULL,
  entityType VARCHAR(256) NOT NULL,
  revision VARCHAR(36) NOT NULL,
  json JSONB NOT NULL,
  PRIMARY KEY (entityId)
);

-- Comments on, and suggested changes to, the text of an entity. They are kept beside the text and
-- not inside it, so an open suggestion never changes what is published.
-- ADR:2026-12-24-article-text-is-drafted-and-reviewed-beside-the-article
CREATE TABLE IF NOT EXISTS inline_review (
  id VARCHAR(36) NOT NULL,
  entityId VARCHAR(36) NOT NULL,
  entityType VARCHAR(256) NOT NULL,
  status VARCHAR(16) NOT NULL,
  createdAt BIGINT NOT NULL,
  json JSONB NOT NULL,
  PRIMARY KEY (id)
);

CREATE INDEX IF NOT EXISTS inline_review_entity_index
  ON inline_review (entityId, status, createdAt);

-- The entities a periodic workflow run asks reviewers to decide on in one batch approval task.
-- batchProcessInstanceId names the Flowable main process of the batch the entity came in, which
-- waits at the approval node until every entity of its batch is decided.
CREATE TABLE IF NOT EXISTS workflow_batch_approval_item (
  id VARCHAR(36) NOT NULL PRIMARY KEY,
  taskId VARCHAR(36) NOT NULL,
  batchProcessInstanceId VARCHAR(64) NOT NULL,
  entityId VARCHAR(36) NOT NULL,
  status VARCHAR(16) NOT NULL,
  json JSONB NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_batch_approval_item_task
  ON workflow_batch_approval_item (taskId, status);

CREATE INDEX IF NOT EXISTS idx_batch_approval_item_batch
  ON workflow_batch_approval_item (batchProcessInstanceId, status);
