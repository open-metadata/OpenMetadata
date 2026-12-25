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

-- Lineage as a graph: one row for each reason an edge exists, and one for each column mapping.
-- entity_relationship stays complete, so reads can go back to it; both are written together
-- (ADR:2026-12-24-lineage-is-stored-as-edge-facts-beside-the-relationship-row). The v220 Java data
-- migration (migration/utils/v220/lineage/LineageRowCopier) fills them.
-- fqn, sort_name and deleted repeat what the asset itself says, so that lineage can be walked, sorted
-- and paged without reading the asset. fqn_hash finds what is inside a schema, database or service.
CREATE TABLE IF NOT EXISTS lineage_node (
    node_key INT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    entity_id VARCHAR(36) NOT NULL,
    entity_type VARCHAR(64) NOT NULL,
    fqn VARCHAR(3072) NOT NULL,
    fqn_hash VARCHAR(768) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    sort_name VARCHAR(256) NOT NULL,
    deleted BOOLEAN NOT NULL DEFAULT FALSE,
    UNIQUE KEY lineage_node_entity (entity_id),
    INDEX lineage_node_fqn (fqn_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- via_key is the pipeline the edge runs through. It is 0 rather than null when there is none: a
-- unique key treats two nulls as different and would store the same edge twice.
CREATE TABLE IF NOT EXISTS lineage_edge (
    edge_key BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    from_key INT NOT NULL,
    to_key INT NOT NULL,
    via_key INT NOT NULL DEFAULT 0,
    source SMALLINT NOT NULL,
    created_at BIGINT NOT NULL,
    last_seen_at BIGINT NOT NULL,
    UNIQUE KEY lineage_edge_fact (from_key, to_key, via_key, source),
    INDEX lineage_edge_upstream (to_key, from_key),
    INDEX lineage_edge_via (via_key, source)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS lineage_edge_detail (
    edge_key BIGINT PRIMARY KEY,
    sql_key INT,
    description_key INT,
    temp_tables MEDIUMTEXT,
    created_by VARCHAR(256),
    updated_by VARCHAR(256)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- name is the column's path inside its asset, so renaming the asset leaves it correct. whole_name
-- marks a name that is not inside the asset and is stored in full, as a dashboard's charts are.
CREATE TABLE IF NOT EXISTS lineage_column (
    column_key INT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    node_key INT NOT NULL,
    name VARCHAR(3072) NOT NULL,
    whole_name BOOLEAN NOT NULL DEFAULT FALSE,
    name_hash VARCHAR(64) NOT NULL,
    sort_name VARCHAR(256) NOT NULL,
    UNIQUE KEY lineage_column_name (node_key, name_hash),
    INDEX lineage_column_sorted (node_key, sort_name, column_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- mapping_no keeps the sources of one function together: concat(a, b) -> c is not a -> c and b -> c.
CREATE TABLE IF NOT EXISTS lineage_column_edge (
    edge_key BIGINT NOT NULL,
    to_column_key INT NOT NULL,
    mapping_no SMALLINT NOT NULL,
    from_column_key INT NOT NULL,
    function_key INT,
    PRIMARY KEY (edge_key, to_column_key, mapping_no, from_column_key),
    INDEX lineage_column_edge_up (to_column_key, from_column_key),
    INDEX lineage_column_edge_down (from_column_key, to_column_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS lineage_text (
    text_key INT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    text_hash VARCHAR(64) NOT NULL,
    body LONGTEXT NOT NULL,
    UNIQUE KEY lineage_text_hash (text_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- The assets whose neighbours changed, both ends of each edge. An edge that is gone could not say
-- which assets it joined, so its key would not do.
CREATE TABLE IF NOT EXISTS lineage_change (
    change_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    node_key INT NOT NULL,
    changed_at BIGINT NOT NULL,
    INDEX lineage_change_time (changed_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- One row when a reason for an edge appears (added) or is gone, so lineage can be walked as it was.
-- The names are those of lineage_edge. Rows are kept for lineage.historyDays, a year by default.
CREATE TABLE IF NOT EXISTS lineage_edge_history (
    history_id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    from_key INT NOT NULL,
    to_key INT NOT NULL,
    via_key INT NOT NULL,
    source SMALLINT NOT NULL,
    added BOOLEAN NOT NULL,
    changed_at BIGINT NOT NULL,
    INDEX lineage_edge_history_down (from_key, changed_at),
    INDEX lineage_edge_history_up (to_key, changed_at),
    INDEX lineage_edge_history_time (changed_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- The impact analyses people saved. query is a LineageQuery. seen_at is when the owner last looked, so
-- that what changed since can be worked out from lineage_edge_history.
CREATE TABLE IF NOT EXISTS lineage_saved_analysis (
    id VARCHAR(36) NOT NULL PRIMARY KEY,
    owner_id VARCHAR(36) NOT NULL,
    name VARCHAR(256) NOT NULL,
    query JSON NOT NULL,
    saved_at BIGINT NOT NULL,
    seen_at BIGINT NOT NULL,
    UNIQUE KEY lineage_saved_analysis_name (owner_id, name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
