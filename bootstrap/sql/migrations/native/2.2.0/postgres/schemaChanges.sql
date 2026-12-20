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

-- Search reindex: entity types rewritten in their live index rather than a staged one, so every
-- server taking part in the job writes those types in place.
ALTER TABLE search_index_job ADD COLUMN IF NOT EXISTS inPlaceIndexMapping JSONB NULL;

-- Search reindex: the keyset cursor each partition starts after, recorded when the job is created.
-- Every server claiming the partition starts at that row; finding it again with OFFSET skips rows
-- once earlier rows are deleted during the run.
ALTER TABLE search_index_partition ADD COLUMN IF NOT EXISTS startCursor TEXT NULL;

-- Search live indexing: when a failed retry may be claimed again. Each failure doubles the wait, up
-- to an hour, so an overloaded or flapping cluster is retried for about a day before dead-lettering.
ALTER TABLE search_index_retry_queue ADD COLUMN IF NOT EXISTS nextAttemptAt BIGINT NOT NULL DEFAULT 0;

-- Scheduled search and RDF repairs: the window of changed rows each has checked, and when it last
-- swept for what remains of rows that are gone. One row per repair; any server may run the next pass.
CREATE TABLE IF NOT EXISTS projection_repair_state (
    name VARCHAR(64) NOT NULL,
    changedSince BIGINT NOT NULL,
    sweptAt BIGINT NOT NULL DEFAULT 0,
    PRIMARY KEY (name)
);

-- Live RDF delivery: a dead letter replayed in the background stays until every failure since the
-- last repair has been replayed, so the projection is reported healthy only when nothing was lost.
ALTER TABLE rdf_live_write_dead_letter ADD COLUMN IF NOT EXISTS replayedAt BIGINT NULL;
