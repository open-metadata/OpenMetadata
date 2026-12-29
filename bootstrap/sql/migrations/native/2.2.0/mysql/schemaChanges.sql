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

-- Early OSS registry builds used ai_skill_entity with fqnHash. Studio owns the
-- same name with nameHash. Move only the OSS table, including its keys and rows.
-- To roll back that OSS upgrade, stop writers and run:
-- ALTER TABLE ai_registry_skill_entity RENAME TO ai_skill_entity;
-- Rename it forward before re-upgrading if the migration is already recorded.
SET @registry_skill_rename = (
    SELECT IF(EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = DATABASE() AND table_name = 'ai_skill_entity'
        AND column_name = 'fqnHash'
    ) AND NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = DATABASE() AND table_name = 'ai_skill_entity'
        AND column_name = 'nameHash'
    ), 'RENAME TABLE ai_skill_entity TO ai_registry_skill_entity', 'SELECT 1')
);
PREPARE registry_skill_stmt FROM @registry_skill_rename;
EXECUTE registry_skill_stmt;
DEALLOCATE PREPARE registry_skill_stmt;

CREATE TABLE IF NOT EXISTS ai_registry_skill_entity (
    id VARCHAR(36) GENERATED ALWAYS AS (json ->> '$.id') STORED NOT NULL,
    name VARCHAR(256) GENERATED ALWAYS AS (json ->> '$.name') NOT NULL,
    fqnHash VARCHAR(768) NOT NULL,
    json JSON NOT NULL,
    updatedAt BIGINT UNSIGNED GENERATED ALWAYS AS (json ->> '$.updatedAt') NOT NULL,
    updatedBy VARCHAR(256) GENERATED ALWAYS AS (json ->> '$.updatedBy') NOT NULL,
    impersonatedBy VARCHAR(256) GENERATED ALWAYS AS (json ->> '$.impersonatedBy') VIRTUAL,
    deleted BOOLEAN GENERATED ALWAYS AS (JSON_EXTRACT(json, '$.deleted')),
    PRIMARY KEY (id),
    UNIQUE KEY unique_name (fqnHash),
    INDEX name_index (name),
    INDEX deleted_index (deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='AI Registry Skill entities';

-- The display-name sort key of the entity lists (displayNameSort column and index on MySQL, an
-- expression index on PostgreSQL) is added by the v220 Java data migration
-- (migration/utils/v220/DisplayNameSortKeys), per
-- ADR:2026-10-22-guarded-index-ddl-runs-from-a-java-data-migration.

-- The lane of a queued live graph write. A team's membership edges, and the deletes of teams and
-- users that remove them, are drained ahead of other queued writes. The column is nullable with no
-- default: a row queued before this migration, or by an older server, has no lane, and no
-- membership write is drained ahead of it.
-- ADR:2026-12-22-team-membership-graph-writes-have-their-own-lane
-- The guarded DDL block is allowed here by
-- ADR:2026-10-22-mysql-guarded-blocks-run-as-one-migration-unit
SET @rdf_live_write_queue_lane_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1
      FROM information_schema.columns
      WHERE table_schema = DATABASE()
        AND table_name = 'rdf_live_write_queue'
        AND column_name = 'lane'
    ),
    'SELECT 1',
    'ALTER TABLE rdf_live_write_queue ADD COLUMN lane SMALLINT NULL, ADD INDEX idx_rdf_live_write_queue_lane (lane, id)'
  )
);
PREPARE rdf_live_write_queue_lane_stmt FROM @rdf_live_write_queue_lane_ddl;
EXECUTE rdf_live_write_queue_lane_stmt;
DEALLOCATE PREPARE rdf_live_write_queue_lane_stmt;

-- Unpublished text of an entity, one row each. The entity keeps its published text until the draft
-- is published, so readers, search and agents never see a draft. `revision` changes with every save.
-- ADR:2026-12-24-article-text-is-drafted-and-reviewed-beside-the-article
CREATE TABLE IF NOT EXISTS content_draft (
  entityId VARCHAR(36) NOT NULL,
  entityType VARCHAR(256) NOT NULL,
  revision VARCHAR(36) NOT NULL,
  json JSON NOT NULL,
  PRIMARY KEY (entityId)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Comments on, and suggested changes to, the text of an entity. They are kept beside the text and
-- not inside it, so an open suggestion never changes what is published.
-- ADR:2026-12-24-article-text-is-drafted-and-reviewed-beside-the-article
CREATE TABLE IF NOT EXISTS inline_review (
  id VARCHAR(36) NOT NULL,
  entityId VARCHAR(36) NOT NULL,
  entityType VARCHAR(256) NOT NULL,
  status VARCHAR(16) NOT NULL,
  createdAt BIGINT NOT NULL,
  json JSON NOT NULL,
  PRIMARY KEY (id),
  KEY inline_review_entity_index (entityId, status, createdAt)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Facts and consumer progress are separate so one target cannot acknowledge another.
CREATE TABLE IF NOT EXISTS metadata_projection_mutation (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    formatVersion INTEGER NOT NULL,
    mutationType VARCHAR(32) NOT NULL,
    entityType VARCHAR(128),
    entityId VARCHAR(36),
    operation VARCHAR(16),
    beforeFqn MEDIUMTEXT,
    afterFqn MEDIUMTEXT,
    beforeFqnHash VARCHAR(768) CHARACTER SET ascii COLLATE ascii_bin,
    afterFqnHash VARCHAR(768) CHARACTER SET ascii COLLATE ascii_bin,
    createdAt BIGINT NOT NULL,
    INDEX projection_locator_before (entityType, beforeFqnHash, entityId),
    INDEX projection_locator_after (entityType, afterFqnHash, entityId),
    INDEX projection_entity_history (entityType, entityId, id)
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
    lastError MEDIUMTEXT,
    PRIMARY KEY (mutationId, target),
    INDEX projection_consumer_pending (target, completed, nextAttemptAt, leaseUntil, mutationId),
    FOREIGN KEY (mutationId) REFERENCES metadata_projection_mutation(id)
);

-- Keep revision state after completion: deleting it would allow an old write to win again.
-- Generation identity must not be merged by case, accent or trailing-space folding.
CREATE TABLE IF NOT EXISTS metadata_projection_work (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    target VARCHAR(16) NOT NULL,
    generation VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
    entityType VARCHAR(128) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin NOT NULL,
    entityId VARCHAR(36) NOT NULL,
    dirtyEpoch BIGINT NOT NULL,
    writeRevision BIGINT NOT NULL DEFAULT 0,
    appliedEpoch BIGINT NOT NULL DEFAULT 0,
    pending BOOLEAN NOT NULL DEFAULT TRUE,
    leaseToken VARCHAR(36),
    leaseUntil BIGINT NOT NULL DEFAULT 0,
    attempts INTEGER NOT NULL DEFAULT 0,
    nextAttemptAt BIGINT NOT NULL DEFAULT 0,
    lastError MEDIUMTEXT,
    uncertain BOOLEAN NOT NULL DEFAULT FALSE,
    UNIQUE (target, generation, entityType, entityId),
    INDEX projection_work_pending (target, generation, pending, nextAttemptAt, leaseUntil, id)
);

-- A relationship batch retains membership in SQL; expansion reads bounded pages by id.
CREATE TABLE IF NOT EXISTS metadata_projection_relationship (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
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
    INDEX projection_relationship_page (mutationId, id),
    FOREIGN KEY (mutationId) REFERENCES metadata_projection_mutation(id)
);

-- Preserve association locators before glossary/tag cleanup or a prefix rename removes them.
CREATE TABLE IF NOT EXISTS metadata_projection_tag_usage (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    mutationId BIGINT NOT NULL,
    source INTEGER NOT NULL,
    tagFQN VARCHAR(512) NOT NULL,
    tagFQNHash VARCHAR(768) CHARACTER SET ascii COLLATE ascii_bin,
    targetFQNHash VARCHAR(768) CHARACTER SET ascii COLLATE ascii_bin,
    INDEX projection_tag_usage_page (mutationId, id),
    FOREIGN KEY (mutationId) REFERENCES metadata_projection_mutation(id)
);

-- Retain field dependencies and metadata before cleanup or a prefix rename removes them.
CREATE TABLE IF NOT EXISTS metadata_projection_field_relationship (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    mutationId BIGINT NOT NULL,
    fromFQNHash VARCHAR(768) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    toFQNHash VARCHAR(768) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    fromFQN VARCHAR(3072) NOT NULL,
    toFQN VARCHAR(3072) NOT NULL,
    fromType VARCHAR(256) NOT NULL,
    toType VARCHAR(256) NOT NULL,
    relation INTEGER NOT NULL,
    jsonSchema VARCHAR(256),
    json JSON,
    INDEX projection_field_relationship_page (mutationId, id),
    FOREIGN KEY (mutationId) REFERENCES metadata_projection_mutation(id)
);

-- Cross-entity extension removal retains owner UUIDs without copying extension JSON.
CREATE TABLE IF NOT EXISTS metadata_projection_extension (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    mutationId BIGINT NOT NULL,
    entityId VARCHAR(36) NOT NULL,
    INDEX projection_extension_page (mutationId, id),
    FOREIGN KEY (mutationId) REFERENCES metadata_projection_mutation(id)
);
