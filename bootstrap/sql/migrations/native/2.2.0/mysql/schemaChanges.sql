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

-- Entity lists sorted by their Name column page on the label shown: the display name, or the
-- name when it is blank, lower-cased and cut to 256 characters. A virtual column and an index on
-- (displayNameSort, id) back the keyset; adding a virtual column does not rebuild the table.
-- ADR:2026-12-10-name-sorted-entity-lists-page-on-a-database-sort-key
SET @database_display_name_sort_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1
      FROM information_schema.columns
      WHERE table_schema = DATABASE()
        AND table_name = 'database_entity'
        AND column_name = 'displayNameSort'
    ),
    'SELECT 1',
    'ALTER TABLE database_entity ADD COLUMN displayNameSort VARCHAR(256) GENERATED ALWAYS AS (LOWER(LEFT(COALESCE(NULLIF(json_unquote(json_extract(`json`, ''$.displayName'')), ''''), json_unquote(json_extract(`json`, ''$.name''))), 256))) VIRTUAL, ADD INDEX idx_database_entity_display_name_sort (displayNameSort, id)'
  )
);
PREPARE database_display_name_sort_stmt FROM @database_display_name_sort_ddl;
EXECUTE database_display_name_sort_stmt;
DEALLOCATE PREPARE database_display_name_sort_stmt;

SET @database_schema_display_name_sort_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1
      FROM information_schema.columns
      WHERE table_schema = DATABASE()
        AND table_name = 'database_schema_entity'
        AND column_name = 'displayNameSort'
    ),
    'SELECT 1',
    'ALTER TABLE database_schema_entity ADD COLUMN displayNameSort VARCHAR(256) GENERATED ALWAYS AS (LOWER(LEFT(COALESCE(NULLIF(json_unquote(json_extract(`json`, ''$.displayName'')), ''''), json_unquote(json_extract(`json`, ''$.name''))), 256))) VIRTUAL, ADD INDEX idx_database_schema_entity_display_name_sort (displayNameSort, id)'
  )
);
PREPARE database_schema_display_name_sort_stmt FROM @database_schema_display_name_sort_ddl;
EXECUTE database_schema_display_name_sort_stmt;
DEALLOCATE PREPARE database_schema_display_name_sort_stmt;

SET @table_display_name_sort_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1
      FROM information_schema.columns
      WHERE table_schema = DATABASE()
        AND table_name = 'table_entity'
        AND column_name = 'displayNameSort'
    ),
    'SELECT 1',
    'ALTER TABLE table_entity ADD COLUMN displayNameSort VARCHAR(256) GENERATED ALWAYS AS (LOWER(LEFT(COALESCE(NULLIF(json_unquote(json_extract(`json`, ''$.displayName'')), ''''), json_unquote(json_extract(`json`, ''$.name''))), 256))) VIRTUAL, ADD INDEX idx_table_entity_display_name_sort (displayNameSort, id)'
  )
);
PREPARE table_display_name_sort_stmt FROM @table_display_name_sort_ddl;
EXECUTE table_display_name_sort_stmt;
DEALLOCATE PREPARE table_display_name_sort_stmt;

SET @stored_procedure_display_name_sort_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1
      FROM information_schema.columns
      WHERE table_schema = DATABASE()
        AND table_name = 'stored_procedure_entity'
        AND column_name = 'displayNameSort'
    ),
    'SELECT 1',
    'ALTER TABLE stored_procedure_entity ADD COLUMN displayNameSort VARCHAR(256) GENERATED ALWAYS AS (LOWER(LEFT(COALESCE(NULLIF(json_unquote(json_extract(`json`, ''$.displayName'')), ''''), json_unquote(json_extract(`json`, ''$.name''))), 256))) VIRTUAL, ADD INDEX idx_stored_procedure_entity_display_name_sort (displayNameSort, id)'
  )
);
PREPARE stored_procedure_display_name_sort_stmt FROM @stored_procedure_display_name_sort_ddl;
EXECUTE stored_procedure_display_name_sort_stmt;
DEALLOCATE PREPARE stored_procedure_display_name_sort_stmt;

SET @topic_display_name_sort_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1
      FROM information_schema.columns
      WHERE table_schema = DATABASE()
        AND table_name = 'topic_entity'
        AND column_name = 'displayNameSort'
    ),
    'SELECT 1',
    'ALTER TABLE topic_entity ADD COLUMN displayNameSort VARCHAR(256) GENERATED ALWAYS AS (LOWER(LEFT(COALESCE(NULLIF(json_unquote(json_extract(`json`, ''$.displayName'')), ''''), json_unquote(json_extract(`json`, ''$.name''))), 256))) VIRTUAL, ADD INDEX idx_topic_entity_display_name_sort (displayNameSort, id)'
  )
);
PREPARE topic_display_name_sort_stmt FROM @topic_display_name_sort_ddl;
EXECUTE topic_display_name_sort_stmt;
DEALLOCATE PREPARE topic_display_name_sort_stmt;

SET @dashboard_display_name_sort_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1
      FROM information_schema.columns
      WHERE table_schema = DATABASE()
        AND table_name = 'dashboard_entity'
        AND column_name = 'displayNameSort'
    ),
    'SELECT 1',
    'ALTER TABLE dashboard_entity ADD COLUMN displayNameSort VARCHAR(256) GENERATED ALWAYS AS (LOWER(LEFT(COALESCE(NULLIF(json_unquote(json_extract(`json`, ''$.displayName'')), ''''), json_unquote(json_extract(`json`, ''$.name''))), 256))) VIRTUAL, ADD INDEX idx_dashboard_entity_display_name_sort (displayNameSort, id)'
  )
);
PREPARE dashboard_display_name_sort_stmt FROM @dashboard_display_name_sort_ddl;
EXECUTE dashboard_display_name_sort_stmt;
DEALLOCATE PREPARE dashboard_display_name_sort_stmt;

SET @dashboard_data_model_display_name_sort_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1
      FROM information_schema.columns
      WHERE table_schema = DATABASE()
        AND table_name = 'dashboard_data_model_entity'
        AND column_name = 'displayNameSort'
    ),
    'SELECT 1',
    'ALTER TABLE dashboard_data_model_entity ADD COLUMN displayNameSort VARCHAR(256) GENERATED ALWAYS AS (LOWER(LEFT(COALESCE(NULLIF(json_unquote(json_extract(`json`, ''$.displayName'')), ''''), json_unquote(json_extract(`json`, ''$.name''))), 256))) VIRTUAL, ADD INDEX idx_dashboard_data_model_entity_display_name_sort (displayNameSort, id)'
  )
);
PREPARE dashboard_data_model_display_name_sort_stmt FROM @dashboard_data_model_display_name_sort_ddl;
EXECUTE dashboard_data_model_display_name_sort_stmt;
DEALLOCATE PREPARE dashboard_data_model_display_name_sort_stmt;

SET @pipeline_display_name_sort_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1
      FROM information_schema.columns
      WHERE table_schema = DATABASE()
        AND table_name = 'pipeline_entity'
        AND column_name = 'displayNameSort'
    ),
    'SELECT 1',
    'ALTER TABLE pipeline_entity ADD COLUMN displayNameSort VARCHAR(256) GENERATED ALWAYS AS (LOWER(LEFT(COALESCE(NULLIF(json_unquote(json_extract(`json`, ''$.displayName'')), ''''), json_unquote(json_extract(`json`, ''$.name''))), 256))) VIRTUAL, ADD INDEX idx_pipeline_entity_display_name_sort (displayNameSort, id)'
  )
);
PREPARE pipeline_display_name_sort_stmt FROM @pipeline_display_name_sort_ddl;
EXECUTE pipeline_display_name_sort_stmt;
DEALLOCATE PREPARE pipeline_display_name_sort_stmt;

SET @ml_model_display_name_sort_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1
      FROM information_schema.columns
      WHERE table_schema = DATABASE()
        AND table_name = 'ml_model_entity'
        AND column_name = 'displayNameSort'
    ),
    'SELECT 1',
    'ALTER TABLE ml_model_entity ADD COLUMN displayNameSort VARCHAR(256) GENERATED ALWAYS AS (LOWER(LEFT(COALESCE(NULLIF(json_unquote(json_extract(`json`, ''$.displayName'')), ''''), json_unquote(json_extract(`json`, ''$.name''))), 256))) VIRTUAL, ADD INDEX idx_ml_model_entity_display_name_sort (displayNameSort, id)'
  )
);
PREPARE ml_model_display_name_sort_stmt FROM @ml_model_display_name_sort_ddl;
EXECUTE ml_model_display_name_sort_stmt;
DEALLOCATE PREPARE ml_model_display_name_sort_stmt;

SET @storage_container_display_name_sort_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1
      FROM information_schema.columns
      WHERE table_schema = DATABASE()
        AND table_name = 'storage_container_entity'
        AND column_name = 'displayNameSort'
    ),
    'SELECT 1',
    'ALTER TABLE storage_container_entity ADD COLUMN displayNameSort VARCHAR(256) GENERATED ALWAYS AS (LOWER(LEFT(COALESCE(NULLIF(json_unquote(json_extract(`json`, ''$.displayName'')), ''''), json_unquote(json_extract(`json`, ''$.name''))), 256))) VIRTUAL, ADD INDEX idx_storage_container_entity_display_name_sort (displayNameSort, id)'
  )
);
PREPARE storage_container_display_name_sort_stmt FROM @storage_container_display_name_sort_ddl;
EXECUTE storage_container_display_name_sort_stmt;
DEALLOCATE PREPARE storage_container_display_name_sort_stmt;

SET @search_index_display_name_sort_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1
      FROM information_schema.columns
      WHERE table_schema = DATABASE()
        AND table_name = 'search_index_entity'
        AND column_name = 'displayNameSort'
    ),
    'SELECT 1',
    'ALTER TABLE search_index_entity ADD COLUMN displayNameSort VARCHAR(256) GENERATED ALWAYS AS (LOWER(LEFT(COALESCE(NULLIF(json_unquote(json_extract(`json`, ''$.displayName'')), ''''), json_unquote(json_extract(`json`, ''$.name''))), 256))) VIRTUAL, ADD INDEX idx_search_index_entity_display_name_sort (displayNameSort, id)'
  )
);
PREPARE search_index_display_name_sort_stmt FROM @search_index_display_name_sort_ddl;
EXECUTE search_index_display_name_sort_stmt;
DEALLOCATE PREPARE search_index_display_name_sort_stmt;

SET @api_collection_display_name_sort_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1
      FROM information_schema.columns
      WHERE table_schema = DATABASE()
        AND table_name = 'api_collection_entity'
        AND column_name = 'displayNameSort'
    ),
    'SELECT 1',
    'ALTER TABLE api_collection_entity ADD COLUMN displayNameSort VARCHAR(256) GENERATED ALWAYS AS (LOWER(LEFT(COALESCE(NULLIF(json_unquote(json_extract(`json`, ''$.displayName'')), ''''), json_unquote(json_extract(`json`, ''$.name''))), 256))) VIRTUAL, ADD INDEX idx_api_collection_entity_display_name_sort (displayNameSort, id)'
  )
);
PREPARE api_collection_display_name_sort_stmt FROM @api_collection_display_name_sort_ddl;
EXECUTE api_collection_display_name_sort_stmt;
DEALLOCATE PREPARE api_collection_display_name_sort_stmt;

SET @api_endpoint_display_name_sort_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1
      FROM information_schema.columns
      WHERE table_schema = DATABASE()
        AND table_name = 'api_endpoint_entity'
        AND column_name = 'displayNameSort'
    ),
    'SELECT 1',
    'ALTER TABLE api_endpoint_entity ADD COLUMN displayNameSort VARCHAR(256) GENERATED ALWAYS AS (LOWER(LEFT(COALESCE(NULLIF(json_unquote(json_extract(`json`, ''$.displayName'')), ''''), json_unquote(json_extract(`json`, ''$.name''))), 256))) VIRTUAL, ADD INDEX idx_api_endpoint_entity_display_name_sort (displayNameSort, id)'
  )
);
PREPARE api_endpoint_display_name_sort_stmt FROM @api_endpoint_display_name_sort_ddl;
EXECUTE api_endpoint_display_name_sort_stmt;
DEALLOCATE PREPARE api_endpoint_display_name_sort_stmt;

SET @directory_display_name_sort_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1
      FROM information_schema.columns
      WHERE table_schema = DATABASE()
        AND table_name = 'directory_entity'
        AND column_name = 'displayNameSort'
    ),
    'SELECT 1',
    'ALTER TABLE directory_entity ADD COLUMN displayNameSort VARCHAR(256) GENERATED ALWAYS AS (LOWER(LEFT(COALESCE(NULLIF(json_unquote(json_extract(`json`, ''$.displayName'')), ''''), json_unquote(json_extract(`json`, ''$.name''))), 256))) VIRTUAL, ADD INDEX idx_directory_entity_display_name_sort (displayNameSort, id)'
  )
);
PREPARE directory_display_name_sort_stmt FROM @directory_display_name_sort_ddl;
EXECUTE directory_display_name_sort_stmt;
DEALLOCATE PREPARE directory_display_name_sort_stmt;

SET @file_display_name_sort_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1
      FROM information_schema.columns
      WHERE table_schema = DATABASE()
        AND table_name = 'file_entity'
        AND column_name = 'displayNameSort'
    ),
    'SELECT 1',
    'ALTER TABLE file_entity ADD COLUMN displayNameSort VARCHAR(256) GENERATED ALWAYS AS (LOWER(LEFT(COALESCE(NULLIF(json_unquote(json_extract(`json`, ''$.displayName'')), ''''), json_unquote(json_extract(`json`, ''$.name''))), 256))) VIRTUAL, ADD INDEX idx_file_entity_display_name_sort (displayNameSort, id)'
  )
);
PREPARE file_display_name_sort_stmt FROM @file_display_name_sort_ddl;
EXECUTE file_display_name_sort_stmt;
DEALLOCATE PREPARE file_display_name_sort_stmt;

SET @spreadsheet_display_name_sort_ddl = (
  SELECT IF(
    EXISTS (
      SELECT 1
      FROM information_schema.columns
      WHERE table_schema = DATABASE()
        AND table_name = 'spreadsheet_entity'
        AND column_name = 'displayNameSort'
    ),
    'SELECT 1',
    'ALTER TABLE spreadsheet_entity ADD COLUMN displayNameSort VARCHAR(256) GENERATED ALWAYS AS (LOWER(LEFT(COALESCE(NULLIF(json_unquote(json_extract(`json`, ''$.displayName'')), ''''), json_unquote(json_extract(`json`, ''$.name''))), 256))) VIRTUAL, ADD INDEX idx_spreadsheet_entity_display_name_sort (displayNameSort, id)'
  )
);
PREPARE spreadsheet_display_name_sort_stmt FROM @spreadsheet_display_name_sort_ddl;
EXECUTE spreadsheet_display_name_sort_stmt;
DEALLOCATE PREPARE spreadsheet_display_name_sort_stmt;
