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

-- Entity lists sorted by their Name column page on the label shown: the display name, or the
-- name when it is blank, lower-cased and cut to 256 characters. An expression index backs the
-- keyset without rewriting the table; EntityDAO repeats the expression verbatim so it is used.
-- ADR:2026-12-10-name-sorted-entity-lists-page-on-a-database-sort-key
CREATE INDEX IF NOT EXISTS idx_database_entity_display_name_sort ON database_entity (
  (LOWER(LEFT(COALESCE(NULLIF(json ->> 'displayName', ''), json ->> 'name'), 256))), id
);

CREATE INDEX IF NOT EXISTS idx_database_schema_entity_display_name_sort ON database_schema_entity (
  (LOWER(LEFT(COALESCE(NULLIF(json ->> 'displayName', ''), json ->> 'name'), 256))), id
);

CREATE INDEX IF NOT EXISTS idx_table_entity_display_name_sort ON table_entity (
  (LOWER(LEFT(COALESCE(NULLIF(json ->> 'displayName', ''), json ->> 'name'), 256))), id
);

CREATE INDEX IF NOT EXISTS idx_stored_procedure_entity_display_name_sort ON stored_procedure_entity (
  (LOWER(LEFT(COALESCE(NULLIF(json ->> 'displayName', ''), json ->> 'name'), 256))), id
);

CREATE INDEX IF NOT EXISTS idx_topic_entity_display_name_sort ON topic_entity (
  (LOWER(LEFT(COALESCE(NULLIF(json ->> 'displayName', ''), json ->> 'name'), 256))), id
);

CREATE INDEX IF NOT EXISTS idx_dashboard_entity_display_name_sort ON dashboard_entity (
  (LOWER(LEFT(COALESCE(NULLIF(json ->> 'displayName', ''), json ->> 'name'), 256))), id
);

CREATE INDEX IF NOT EXISTS idx_dashboard_data_model_entity_display_name_sort ON dashboard_data_model_entity (
  (LOWER(LEFT(COALESCE(NULLIF(json ->> 'displayName', ''), json ->> 'name'), 256))), id
);

CREATE INDEX IF NOT EXISTS idx_pipeline_entity_display_name_sort ON pipeline_entity (
  (LOWER(LEFT(COALESCE(NULLIF(json ->> 'displayName', ''), json ->> 'name'), 256))), id
);

CREATE INDEX IF NOT EXISTS idx_ml_model_entity_display_name_sort ON ml_model_entity (
  (LOWER(LEFT(COALESCE(NULLIF(json ->> 'displayName', ''), json ->> 'name'), 256))), id
);

CREATE INDEX IF NOT EXISTS idx_storage_container_entity_display_name_sort ON storage_container_entity (
  (LOWER(LEFT(COALESCE(NULLIF(json ->> 'displayName', ''), json ->> 'name'), 256))), id
);

CREATE INDEX IF NOT EXISTS idx_search_index_entity_display_name_sort ON search_index_entity (
  (LOWER(LEFT(COALESCE(NULLIF(json ->> 'displayName', ''), json ->> 'name'), 256))), id
);

CREATE INDEX IF NOT EXISTS idx_api_collection_entity_display_name_sort ON api_collection_entity (
  (LOWER(LEFT(COALESCE(NULLIF(json ->> 'displayName', ''), json ->> 'name'), 256))), id
);

CREATE INDEX IF NOT EXISTS idx_api_endpoint_entity_display_name_sort ON api_endpoint_entity (
  (LOWER(LEFT(COALESCE(NULLIF(json ->> 'displayName', ''), json ->> 'name'), 256))), id
);

CREATE INDEX IF NOT EXISTS idx_directory_entity_display_name_sort ON directory_entity (
  (LOWER(LEFT(COALESCE(NULLIF(json ->> 'displayName', ''), json ->> 'name'), 256))), id
);

CREATE INDEX IF NOT EXISTS idx_file_entity_display_name_sort ON file_entity (
  (LOWER(LEFT(COALESCE(NULLIF(json ->> 'displayName', ''), json ->> 'name'), 256))), id
);

CREATE INDEX IF NOT EXISTS idx_spreadsheet_entity_display_name_sort ON spreadsheet_entity (
  (LOWER(LEFT(COALESCE(NULLIF(json ->> 'displayName', ''), json ->> 'name'), 256))), id
);
