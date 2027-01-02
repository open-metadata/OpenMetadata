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

-- Facts and consumer progress are separate so one target cannot acknowledge another.
CREATE TABLE IF NOT EXISTS metadata_projection_mutation (
    id BIGSERIAL PRIMARY KEY,
    formatVersion INTEGER NOT NULL,
    mutationType VARCHAR(32) NOT NULL,
    entityType VARCHAR(128),
    entityId VARCHAR(36),
    operation VARCHAR(16),
    beforeFqn TEXT,
    afterFqn TEXT,
    beforeFqnHash VARCHAR(768),
    afterFqnHash VARCHAR(768),
    createdAt BIGINT NOT NULL
);

CREATE TABLE IF NOT EXISTS metadata_projection_consumer (
    mutationId BIGINT NOT NULL,
    target VARCHAR(16) NOT NULL,
    completed BOOLEAN NOT NULL DEFAULT FALSE,
    cursorValue VARCHAR(2048),
    leaseToken VARCHAR(36),
    leaseUntil BIGINT NOT NULL DEFAULT 0,
    attempts INTEGER NOT NULL DEFAULT 0,
    nextAttemptAt BIGINT NOT NULL DEFAULT 0,
    lastError TEXT,
    PRIMARY KEY (mutationId, target),
    FOREIGN KEY (mutationId) REFERENCES metadata_projection_mutation(id)
);

CREATE INDEX IF NOT EXISTS projection_consumer_pending
    ON metadata_projection_consumer (target, completed, nextAttemptAt, leaseUntil, mutationId);

-- Keep revision state after completion: deleting it would allow an old write to win again.
CREATE TABLE IF NOT EXISTS metadata_projection_work (
    id BIGSERIAL PRIMARY KEY,
    target VARCHAR(16) NOT NULL,
    generation VARCHAR(128) NOT NULL,
    entityType VARCHAR(128) NOT NULL,
    entityId VARCHAR(36) NOT NULL,
    dirtyEpoch BIGINT NOT NULL,
    writeRevision BIGINT NOT NULL DEFAULT 0,
    appliedEpoch BIGINT NOT NULL DEFAULT 0,
    pending BOOLEAN NOT NULL DEFAULT TRUE,
    leaseToken VARCHAR(36),
    leaseUntil BIGINT NOT NULL DEFAULT 0,
    attempts INTEGER NOT NULL DEFAULT 0,
    nextAttemptAt BIGINT NOT NULL DEFAULT 0,
    lastError TEXT,
    uncertain BOOLEAN NOT NULL DEFAULT FALSE,
    UNIQUE (target, generation, entityType, entityId)
);

CREATE INDEX IF NOT EXISTS projection_work_pending
    ON metadata_projection_work (target, generation, pending, nextAttemptAt, leaseUntil, id);

CREATE INDEX IF NOT EXISTS projection_locator_before ON metadata_projection_mutation (entityType, beforeFqnHash, entityId);
CREATE INDEX IF NOT EXISTS projection_locator_after ON metadata_projection_mutation (entityType, afterFqnHash, entityId);
CREATE INDEX IF NOT EXISTS projection_entity_history ON metadata_projection_mutation (entityType, entityId, id);

-- A relationship batch retains membership in SQL; expansion reads bounded pages by id.
CREATE TABLE IF NOT EXISTS metadata_projection_relationship (
    id BIGSERIAL PRIMARY KEY,
    mutationId BIGINT NOT NULL,
    fromId VARCHAR(36) NOT NULL,
    toId VARCHAR(36) NOT NULL,
    fromEntity VARCHAR(256) NOT NULL,
    toEntity VARCHAR(256) NOT NULL,
    relation INTEGER NOT NULL,
    relationType VARCHAR(256) NOT NULL,
    relationshipId VARCHAR(36),
    relationshipTypeId VARCHAR(36),
    pipelineId VARCHAR(36),
    FOREIGN KEY (mutationId) REFERENCES metadata_projection_mutation(id)
);
CREATE INDEX IF NOT EXISTS projection_relationship_page
    ON metadata_projection_relationship (mutationId, id);

-- Preserve association locators before glossary/tag cleanup or a prefix rename removes them.
CREATE TABLE IF NOT EXISTS metadata_projection_tag_usage (
    id BIGSERIAL PRIMARY KEY,
    mutationId BIGINT NOT NULL,
    source INTEGER NOT NULL,
    tagFQN VARCHAR(512) NOT NULL,
    tagFQNHash VARCHAR(768),
    targetFQNHash VARCHAR(768),
    FOREIGN KEY (mutationId) REFERENCES metadata_projection_mutation(id)
);
CREATE INDEX IF NOT EXISTS projection_tag_usage_page
    ON metadata_projection_tag_usage (mutationId, id);

-- Retain field dependencies and metadata before cleanup or a prefix rename removes them.
CREATE TABLE IF NOT EXISTS metadata_projection_field_relationship (
    id BIGSERIAL PRIMARY KEY,
    mutationId BIGINT NOT NULL,
    fromFQNHash VARCHAR(768) NOT NULL,
    toFQNHash VARCHAR(768) NOT NULL,
    fromFQN VARCHAR(3072) NOT NULL,
    toFQN VARCHAR(3072) NOT NULL,
    fromType VARCHAR(256) NOT NULL,
    toType VARCHAR(256) NOT NULL,
    relation INTEGER NOT NULL,
    jsonSchema VARCHAR(256),
    json JSONB,
    FOREIGN KEY (mutationId) REFERENCES metadata_projection_mutation(id)
);
CREATE INDEX IF NOT EXISTS projection_field_relationship_page
    ON metadata_projection_field_relationship (mutationId, id);

-- Cross-entity extension removal retains owner UUIDs without copying extension JSON.
CREATE TABLE IF NOT EXISTS metadata_projection_extension (
    id BIGSERIAL PRIMARY KEY,
    mutationId BIGINT NOT NULL REFERENCES metadata_projection_mutation(id),
    entityId VARCHAR(36) NOT NULL
);
CREATE INDEX IF NOT EXISTS projection_extension_page ON metadata_projection_extension(mutationId, id);
