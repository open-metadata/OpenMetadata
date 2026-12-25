/*
 *  Copyright 2021 Collate
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *  http://www.apache.org/licenses/LICENSE-2.0
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package org.openmetadata.service.jdbi3;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.jdbi3.ListFilter.escapeLikeBindValue;
import static org.openmetadata.service.jdbi3.TermRelationMetadataCodec.DEFAULT_RELATION_TYPE;
import static org.openmetadata.service.jdbi3.locator.ConnectionType.MYSQL;
import static org.openmetadata.service.jdbi3.locator.ConnectionType.POSTGRES;

import com.google.common.collect.Lists;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.Builder;
import lombok.Getter;
import lombok.Setter;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.commons.lang3.tuple.Triple;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.sqlobject.CreateSqlObject;
import org.jdbi.v3.sqlobject.SqlObject;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindBean;
import org.jdbi.v3.sqlobject.customizer.BindBeanList;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.customizer.BindMap;
import org.jdbi.v3.sqlobject.customizer.BindMethods;
import org.jdbi.v3.sqlobject.customizer.Define;
import org.jdbi.v3.sqlobject.statement.BatchChunkSize;
import org.jdbi.v3.sqlobject.statement.SqlBatch;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import org.jdbi.v3.sqlobject.statement.UseRowMapper;
import org.jdbi.v3.sqlobject.transaction.Transaction;
import org.openmetadata.schema.analytics.ReportData;
import org.openmetadata.schema.entity.data.Query;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.RelationshipTypeUsage;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlBatch;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlQuery;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlUpdate;
import org.openmetadata.service.ontology.RelationshipTypeIds;
import org.openmetadata.service.util.DomainLineageRecovery;
import org.openmetadata.service.util.EntityUtil;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.JsonStorageUtils;
import org.openmetadata.service.util.jdbi.BindConcat;
import org.openmetadata.service.util.jdbi.BindFQN;
import org.openmetadata.service.util.jdbi.BindJson;
import org.openmetadata.service.util.jdbi.BindUUID;

public interface CoreRelationshipDAOs {
  @CreateSqlObject
  EntityRelationshipDAO relationshipDAO();

  @CreateSqlObject
  FieldRelationshipDAO fieldRelationshipDAO();

  @CreateSqlObject
  EntityExtensionDAO entityExtensionDAO();

  @CreateSqlObject
  CustomPropertyReferenceDAO customPropertyReferenceDAO();

  @CreateSqlObject
  DomainLineageGuardDAO domainLineageGuardDAO();

  @CreateSqlObject
  DomainLineageRebuildStateDAO domainLineageRebuildStateDAO();

  @CreateSqlObject
  WorkflowSubjectGuardDAO workflowSubjectGuardDAO();

  interface EntityExtensionDAO extends SqlObject {
    @ConnectionAwareSqlUpdate(
        value =
            "REPLACE INTO entity_extension(id, extension, jsonSchema, json) "
                + "VALUES (:id, :extension, :jsonSchema, :json)",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO entity_extension(id, extension, jsonSchema, json) "
                + "VALUES (:id, :extension, :jsonSchema, (:json :: jsonb)) "
                + "ON CONFLICT (id, extension) DO UPDATE SET jsonSchema = EXCLUDED.jsonSchema, json = EXCLUDED.json",
        connectionType = POSTGRES)
    void insert(
        @BindUUID("id") UUID id,
        @Bind("extension") String extension,
        @Bind("jsonSchema") String jsonSchema,
        @BindJson("json") String json);

    /**
     * Inserts the row only when none exists for this entity and extension; returns rows added. MySQL
     * uses INSERT IGNORE, which also turns other insert errors into warnings: with the driver's
     * found-rows default, ON DUPLICATE KEY UPDATE would report 1 for an existing row.
     */
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT IGNORE INTO entity_extension(id, extension, jsonSchema, json) "
                + "VALUES (:id, :extension, :jsonSchema, :json)",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO entity_extension(id, extension, jsonSchema, json) "
                + "VALUES (:id, :extension, :jsonSchema, (:json :: jsonb)) "
                + "ON CONFLICT (id, extension) DO NOTHING",
        connectionType = POSTGRES)
    int insertIfAbsent(
        @BindUUID("id") UUID id,
        @Bind("extension") String extension,
        @Bind("jsonSchema") String jsonSchema,
        @BindJson("json") String json);

    /** Replaces the row's json only while it still equals {@code expected}; returns rows changed. */
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE entity_extension SET json = :json "
                + "WHERE id = :id AND extension = :extension AND json = CAST(:expected AS JSON)",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE entity_extension SET json = (:json :: jsonb) "
                + "WHERE id = :id AND extension = :extension AND json = (:expected :: jsonb)",
        connectionType = POSTGRES)
    int replaceIfEquals(
        @BindUUID("id") UUID id,
        @Bind("extension") String extension,
        @Bind("expected") String expected,
        @BindJson("json") String json);

    @Transaction
    @ConnectionAwareSqlBatch(
        value =
            "REPLACE INTO entity_extension(id, extension, jsonSchema, json) "
                + "VALUES (:id, :extension, :jsonSchema, :json)",
        connectionType = MYSQL)
    @ConnectionAwareSqlBatch(
        value =
            "INSERT INTO entity_extension(id, extension, jsonSchema, json) "
                + "VALUES (:id, :extension, :jsonSchema, (:json :: jsonb)) "
                + "ON CONFLICT (id, extension) DO UPDATE SET jsonSchema = EXCLUDED.jsonSchema, json = EXCLUDED.json",
        connectionType = POSTGRES)
    void insertMany(
        @BindUUID("id") List<UUID> id,
        @Bind("extension") List<String> extension,
        @Bind("jsonSchema") String jsonSchema,
        @BindJson("json") List<String> json);

    @Transaction
    @ConnectionAwareSqlBatch(
        value =
            "INSERT INTO entity_extension(id, extension, jsonSchema, json) "
                + "VALUES (:id, :extension, :jsonSchema, JSON_OBJECT('revision', 1)) "
                + "ON DUPLICATE KEY UPDATE jsonSchema = VALUES(jsonSchema), "
                + "json = JSON_SET(entity_extension.json, '$.revision', "
                + "COALESCE(CAST(JSON_UNQUOTE(JSON_EXTRACT(entity_extension.json, '$.revision')) AS UNSIGNED), 0) + 1)",
        connectionType = MYSQL)
    @ConnectionAwareSqlBatch(
        value =
            "INSERT INTO entity_extension(id, extension, jsonSchema, json) "
                + "VALUES (:id, :extension, :jsonSchema, jsonb_build_object('revision', 1)) "
                + "ON CONFLICT (id, extension) DO UPDATE SET jsonSchema = EXCLUDED.jsonSchema, "
                + "json = jsonb_build_object('revision', "
                + "COALESCE((entity_extension.json ->> 'revision')::bigint, 0) + 1)",
        connectionType = POSTGRES)
    @BatchChunkSize(100)
    void incrementRevisions(
        @BindUUID("id") List<UUID> ids,
        @Bind("extension") String extension,
        @Bind("jsonSchema") String jsonSchema);

    @SqlQuery("SELECT json FROM entity_extension WHERE id = :id AND extension = :extension")
    String getExtension(@BindUUID("id") UUID id, @Bind("extension") String extension);

    @SqlQuery(
        "SELECT json FROM entity_extension WHERE id = :id AND extension = :extension FOR UPDATE")
    String getExtensionForUpdate(@BindUUID("id") UUID id, @Bind("extension") String extension);

    @SqlQuery(
        "SELECT id FROM entity_extension WHERE extension = :extension AND id > :after ORDER BY id LIMIT :limit")
    List<String> listExtensionIds(
        @Bind("extension") String extension, @Bind("after") String after, @Bind("limit") int limit);

    @SqlQuery(
        "SELECT extension FROM entity_extension WHERE id = :id AND extension "
            + "LIKE CONCAT (:extensionPrefix, '.%')")
    List<String> getExtensionNames(
        @BindUUID("id") UUID id, @Bind("extensionPrefix") String extensionPrefix);

    @SqlQuery(
        "SELECT id, extension, json "
            + "FROM entity_extension "
            + "WHERE id IN (<ids>) AND extension LIKE :extension "
            + "ORDER BY id, extension")
    @RegisterRowMapper(ExtensionRecordWithIdMapper.class)
    List<ExtensionRecordWithId> getExtensionsBatchInternal(
        @BindList("ids") List<String> ids,
        @BindConcat(
                value = "extension",
                parts = {":extensionPrefix", ".%"})
            String extensionPrefix);

    default List<ExtensionRecordWithId> getExtensionsBatch(
        List<String> ids, String extensionPrefix) {
      return EntityDAO.queryInChunks(
          ids, chunk -> getExtensionsBatchInternal(chunk, extensionPrefix));
    }

    @SqlQuery(
        "SELECT id, extension, json "
            + "FROM entity_extension "
            + "WHERE id IN (<ids>) AND extension = :extension "
            + "ORDER BY id, extension")
    @RegisterRowMapper(ExtensionRecordWithIdMapper.class)
    List<ExtensionRecordWithId> getExtensionBatchInternal(
        @BindList("ids") List<String> ids, @Bind("extension") String extension);

    default List<ExtensionRecordWithId> getExtensionBatch(List<String> ids, String extension) {
      return EntityDAO.queryInChunks(ids, chunk -> getExtensionBatchInternal(chunk, extension));
    }

    @SqlQuery(
        "SELECT id, extension, json, jsonschema "
            + "FROM entity_extension "
            + "WHERE extension = :extension "
            + "ORDER BY id")
    @RegisterRowMapper(ExtensionWithIdAndSchemaRowMapper.class)
    List<ExtensionWithIdAndSchemaObject> getAllWithExtension(@Bind("extension") String extension);

    @SqlQuery(
        "SELECT id, extension FROM entity_extension "
            + "WHERE extension IN (<extensions>) "
            + "AND (extension, id) > (:afterExtension, :afterId) "
            + "ORDER BY extension, id LIMIT :limit")
    @RegisterRowMapper(ExtensionKeyMapper.class)
    List<ExtensionKey> listExtensionKeys(
        @BindList("extensions") List<String> extensions,
        @Bind("afterExtension") String afterExtension,
        @Bind("afterId") String afterId,
        @Bind("limit") int limit);

    @SqlQuery(
        "SELECT id, extension, json, jsonschema "
            + "FROM entity_extension "
            + "WHERE extension LIKE :extension "
            + "ORDER BY id, extension")
    @RegisterRowMapper(ExtensionWithIdAndSchemaRowMapper.class)
    List<ExtensionWithIdAndSchemaObject> getExtensionsByPrefixBatch(
        @BindConcat(
                value = "extension",
                parts = {":extensionPrefix", "%"})
            String extensionPrefix);

    @Transaction
    @ConnectionAwareSqlBatch(
        value =
            "INSERT INTO entity_extension (id, extension, json, jsonschema) "
                + "VALUES (:id, :extension, :json, :jsonschema) "
                + "ON DUPLICATE KEY UPDATE json = VALUES(json), jsonschema = VALUES(jsonschema)",
        connectionType = MYSQL)
    @ConnectionAwareSqlBatch(
        value =
            "INSERT INTO entity_extension (id, extension, json,jsonschema) VALUES (:id, :extension, :json::jsonb,:jsonschema) "
                + "ON CONFLICT (id, extension) DO UPDATE SET json = EXCLUDED.json , jsonschema = EXCLUDED.jsonschema",
        connectionType = POSTGRES)
    void bulkUpsertExtensionsInternal(
        @BindBean List<ExtensionWithIdAndSchemaObject> extensionWithIdObjects);

    default void bulkUpsertExtensions(List<ExtensionWithIdAndSchemaObject> extensionWithIdObjects) {
      List<ExtensionWithIdAndSchemaObject> sanitizedExtensions =
          extensionWithIdObjects.stream()
              .map(
                  extension ->
                      ExtensionWithIdAndSchemaObject.builder()
                          .id(extension.getId())
                          .extension(extension.getExtension())
                          .json(JsonStorageUtils.sanitizeNulCharacters(extension.getJson()))
                          .jsonschema(extension.getJsonschema())
                          .build())
              .toList();
      bulkUpsertExtensionsInternal(sanitizedExtensions);
    }

    @RegisterRowMapper(ExtensionMapper.class)
    @SqlQuery(
        "SELECT extension, json FROM entity_extension WHERE id = :id AND extension "
            + "LIKE CONCAT (:extensionPrefix, '.%') "
            + "ORDER BY extension")
    List<ExtensionRecord> getExtensions(
        @BindUUID("id") UUID id, @Bind("extensionPrefix") String extensionPrefix);

    @RegisterRowMapper(ExtensionMapper.class)
    @SqlQuery(
        "SELECT extension, json FROM entity_extension WHERE id = :id AND jsonschema = :jsonSchema "
            + "ORDER BY extension")
    List<ExtensionRecord> getExtensionsByJsonSchema(
        @BindUUID("id") UUID id, @Bind("jsonSchema") String jsonSchema);

    @SqlQuery(
        "SELECT extension, json FROM entity_extension "
            + "WHERE id = :id AND extension IN (<extensions>) ORDER BY extension")
    @RegisterRowMapper(ExtensionMapper.class)
    List<ExtensionRecord> getExtensionsByKeysInternal(
        @BindUUID("id") UUID id, @BindList("extensions") List<String> extensions);

    default List<ExtensionRecord> getExtensionsByKeys(UUID id, List<String> extensions) {
      return EntityDAO.queryInChunks(extensions, chunk -> getExtensionsByKeysInternal(id, chunk));
    }

    // Bulk updates can commit history before replacing the current row. Prefer the current copy
    // of an overlapping snapshot; hydrated history JSON need not equal the current storage JSON.
    String MYSQL_HISTORY_WITHOUT_CURRENT =
        "AND NOT EXISTS (SELECT 1 FROM <table> current_entity "
            + "WHERE current_entity.id = entity_extension.id "
            + "AND current_entity.updatedAt = entity_extension.updatedAt "
            + "AND JSON_EXTRACT(current_entity.json, '$.version') = "
            + "JSON_EXTRACT(entity_extension.json, '$.version')) ";

    String POSTGRES_HISTORY_WITHOUT_CURRENT =
        "AND NOT EXISTS (SELECT 1 FROM <table> current_entity "
            + "WHERE current_entity.id = entity_extension.id "
            + "AND current_entity.updatedAt = entity_extension.updatedAt "
            + "AND current_entity.json::jsonb -> 'version' = entity_extension.json -> 'version') ";

    // Filter overlaps before each branch's LIMIT so pages remain full. Keeping the keyset and
    // LIMIT inside each branch bounds the JSON materialised for the final UNION ALL to two pages.
    @ConnectionAwareSqlQuery(
        value =
            "SELECT json FROM ("
                + "(SELECT id, updatedAt, json FROM entity_extension "
                + "WHERE updatedAt >= :startTs "
                + "AND updatedAt <= :endTs "
                + "AND jsonSchema = :entityType "
                + MYSQL_HISTORY_WITHOUT_CURRENT
                + "<cursorCondition> "
                + "ORDER BY updatedAt <sortOrder>, id <sortOrder> "
                + "LIMIT :limit) "
                + "UNION ALL "
                + "(SELECT id, updatedAt, json FROM <table> "
                + "WHERE updatedAt >= :startTs AND "
                + "updatedAt <= :endTs "
                + "<cursorCondition> "
                + "ORDER BY updatedAt <sortOrder>, id <sortOrder> "
                + "LIMIT :limit) "
                + ") combined "
                + "ORDER BY updatedAt <sortOrder>, id <sortOrder> "
                + "LIMIT :limit",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT json FROM ("
                + "(SELECT id, updatedAt, json FROM entity_extension "
                + "WHERE updatedAt >= :startTs "
                + "AND updatedAt <= :endTs "
                + "AND jsonSchema = :entityType "
                + POSTGRES_HISTORY_WITHOUT_CURRENT
                + "<cursorCondition> "
                + "ORDER BY updatedAt <sortOrder>, id <sortOrder> "
                + "LIMIT :limit) "
                + "UNION ALL "
                + "(SELECT id, updatedAt, json::jsonb FROM <table> "
                + "WHERE updatedAt >= :startTs AND "
                + "updatedAt <= :endTs "
                + "<cursorCondition> "
                + "ORDER BY updatedAt <sortOrder>, id <sortOrder> "
                + "LIMIT :limit) "
                + ") combined "
                + "ORDER BY updatedAt <sortOrder>, id <sortOrder> "
                + "LIMIT :limit",
        connectionType = POSTGRES)
    @RegisterRowMapper(ExtensionMapper.class)
    List<String> getEntityHistoryByTimestampRange(
        @Define("table") String table,
        @Bind("startTs") long startTs,
        @Bind("endTs") long endTs,
        @Define("cursorCondition") String cursorCondition,
        @Define("sortOrder") String sortOrder,
        @Bind("entityType") String entityType,
        @Bind("cursorUpdatedAt") Long cursorUpdatedAt,
        @Bind("cursorId") String cursorId,
        @Bind("limit") int limit);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT SUM(cnt) FROM ("
                + "SELECT COUNT(*) AS cnt FROM entity_extension "
                + "WHERE updatedAt >= :startTs "
                + "AND updatedAt <= :endTs "
                + "AND jsonSchema = :entityType "
                + MYSQL_HISTORY_WITHOUT_CURRENT
                + "UNION ALL "
                + "SELECT COUNT(*) AS cnt FROM <table> "
                + "WHERE updatedAt >= :startTs AND "
                + "updatedAt <= :endTs"
                + ") total_counts",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT SUM(cnt) FROM ("
                + "SELECT COUNT(*) AS cnt FROM entity_extension "
                + "WHERE updatedAt >= :startTs "
                + "AND updatedAt <= :endTs "
                + "AND jsonSchema = :entityType "
                + POSTGRES_HISTORY_WITHOUT_CURRENT
                + "UNION ALL "
                + "SELECT COUNT(*) AS cnt FROM <table> "
                + "WHERE updatedAt >= :startTs AND "
                + "updatedAt <= :endTs"
                + ") total_counts",
        connectionType = POSTGRES)
    int getEntityHistoryByTimestampRangeCount(
        @Define("table") String table,
        @Bind("startTs") long startTs,
        @Bind("endTs") long endTs,
        @Bind("entityType") String entityType);

    @RegisterRowMapper(ExtensionMapper.class)
    @SqlQuery(
        "SELECT extension, json FROM entity_extension WHERE id = :id AND extension "
            + "LIKE CONCAT (:extensionPrefix, '.%') "
            + "ORDER BY extension DESC "
            + "LIMIT :limit OFFSET :offset")
    List<ExtensionRecord> getExtensionsWithOffset(
        @BindUUID("id") UUID id,
        @Bind("extensionPrefix") String extensionPrefix,
        @Bind("limit") int limit,
        @Bind("offset") int offset);

    @SqlUpdate("DELETE FROM entity_extension WHERE id = :id AND extension = :extension")
    void delete(@BindUUID("id") UUID id, @Bind("extension") String extension);

    @SqlUpdate("DELETE FROM entity_extension WHERE extension = :extension")
    void deleteExtension(@Bind("extension") String extension);

    @SqlUpdate("DELETE FROM entity_extension WHERE id = :id")
    void deleteAll(@BindUUID("id") UUID id);

    @SqlUpdate("DELETE FROM entity_extension WHERE id IN (<ids>)")
    void deleteAllBatchInternal(@BindList("ids") List<String> ids);

    default void deleteAllBatch(List<String> ids) {
      EntityDAO.updateInChunks(ids, this::deleteAllBatchInternal);
    }

    @SqlUpdate("DELETE FROM entity_extension WHERE id IN (<ids>) AND jsonSchema = :jsonSchema")
    void deleteByJsonSchemaBatchInternal(
        @BindList("ids") List<String> ids, @Bind("jsonSchema") String jsonSchema);

    /**
     * Batch-delete only the rows of a given jsonSchema for the ids -- one statement per chunk. Used
     * to clear an entity's own custom-property rows ("customFieldSchema") without touching its
     * columnExtension or version rows the way deleteAllBatch() would.
     */
    default void deleteByJsonSchemaBatch(List<String> ids, String jsonSchema) {
      EntityDAO.updateInChunks(ids, chunk -> deleteByJsonSchemaBatchInternal(chunk, jsonSchema));
    }
  }

  /**
   * Rows of {@code custom_property_reference}: the only home of entityReference and
   * entityReferenceList custom-property values. {@code columnKey} is empty for entity-level values.
   */
  interface CustomPropertyReferenceDAO {
    String COLUMNS =
        "id, columnKey, propertyName, targetId, holderType, targetType, position, json";

    @Transaction
    @ConnectionAwareSqlBatch(
        value =
            "INSERT INTO custom_property_reference("
                + COLUMNS
                + ") VALUES (:id, "
                + ":columnKey, :propertyName, :targetId, :holderType, :targetType, :position, :json) "
                + "ON DUPLICATE KEY UPDATE id = id",
        connectionType = MYSQL)
    @ConnectionAwareSqlBatch(
        value =
            "INSERT INTO custom_property_reference("
                + COLUMNS
                + ") VALUES (:id, :columnKey, "
                + ":propertyName, :targetId, :holderType, :targetType, :position, (:json :: jsonb)) "
                + "ON CONFLICT DO NOTHING",
        connectionType = POSTGRES)
    @BatchChunkSize(500)
    void insertManyInternal(@BindMethods List<ReferenceRow> rows);

    default void insertMany(List<ReferenceRow> rows) {
      if (!nullOrEmpty(rows)) {
        insertManyInternal(rows);
      }
    }

    @Transaction
    @ConnectionAwareSqlBatch(
        value =
            "UPDATE custom_property_reference SET position = :position, json = :json, "
                + "targetType = :targetType "
                + "WHERE id = :id AND columnKey = :columnKey AND propertyName = :propertyName "
                + "AND targetId = :targetId",
        connectionType = MYSQL)
    @ConnectionAwareSqlBatch(
        value =
            "UPDATE custom_property_reference SET position = :position, json = (:json :: jsonb), "
                + "targetType = :targetType "
                + "WHERE id = :id AND columnKey = :columnKey AND propertyName = :propertyName "
                + "AND targetId = :targetId",
        connectionType = POSTGRES)
    @BatchChunkSize(500)
    void updateManyInternal(@BindMethods List<ReferenceRow> rows);

    default void updateMany(List<ReferenceRow> rows) {
      if (!nullOrEmpty(rows)) {
        updateManyInternal(rows);
      }
    }

    @SqlBatch(
        "DELETE FROM custom_property_reference WHERE id = :id AND columnKey = :columnKey "
            + "AND propertyName = :propertyName AND targetId = :targetId")
    @BatchChunkSize(500)
    void deleteManyInternal(@BindMethods List<ReferenceRow> rows);

    default void deleteMany(List<ReferenceRow> rows) {
      if (!nullOrEmpty(rows)) {
        deleteManyInternal(rows);
      }
    }

    @SqlQuery(
        "SELECT "
            + COLUMNS
            + " FROM custom_property_reference WHERE id IN (<ids>) "
            + "AND columnKey = '' ORDER BY id, propertyName, position")
    @RegisterRowMapper(ReferenceRowMapper.class)
    List<ReferenceRow> findEntityLevelInternal(@BindList("ids") List<String> ids);

    default List<ReferenceRow> findEntityLevel(List<String> holderIds) {
      return nullOrEmpty(holderIds)
          ? List.of()
          : EntityDAO.queryInChunks(holderIds, this::findEntityLevelInternal);
    }

    @SqlQuery(
        "SELECT "
            + COLUMNS
            + " FROM custom_property_reference WHERE id IN (<ids>) "
            + "AND columnKey <> '' ORDER BY id, columnKey, propertyName, position")
    @RegisterRowMapper(ReferenceRowMapper.class)
    List<ReferenceRow> findColumnLevelInternal(@BindList("ids") List<String> ids);

    default List<ReferenceRow> findColumnLevel(List<String> holderIds) {
      return nullOrEmpty(holderIds)
          ? List.of()
          : EntityDAO.queryInChunks(holderIds, this::findColumnLevelInternal);
    }

    @SqlQuery(
        "SELECT "
            + COLUMNS
            + " FROM custom_property_reference WHERE id = :id "
            + "AND columnKey IN (<keys>) ORDER BY columnKey, propertyName, position")
    @RegisterRowMapper(ReferenceRowMapper.class)
    List<ReferenceRow> findColumnsInternal(
        @BindUUID("id") UUID id, @BindList("keys") List<String> columnKeys);

    default List<ReferenceRow> findColumns(UUID holderId, List<String> columnKeys) {
      return nullOrEmpty(columnKeys)
          ? List.of()
          : EntityDAO.queryInChunks(columnKeys, chunk -> findColumnsInternal(holderId, chunk));
    }

    @SqlQuery(
        "SELECT "
            + COLUMNS
            + " FROM custom_property_reference WHERE id IN (<ids>) AND columnKey = :columnKey "
            + "ORDER BY id, propertyName, position")
    @RegisterRowMapper(ReferenceRowMapper.class)
    List<ReferenceRow> findByColumnKeyInternal(
        @BindList("ids") List<String> ids, @Bind("columnKey") String columnKey);

    /** The rows of holders under one column key, such as the marker of glossary term properties. */
    default List<ReferenceRow> findByColumnKey(List<String> holderIds, String columnKey) {
      return nullOrEmpty(holderIds)
          ? List.of()
          : EntityDAO.queryInChunks(holderIds, chunk -> findByColumnKeyInternal(chunk, columnKey));
    }

    @SqlQuery("SELECT " + COLUMNS + " FROM custom_property_reference WHERE targetId IN (<ids>)")
    @RegisterRowMapper(ReferenceRowMapper.class)
    List<ReferenceRow> findByTargetsInternal(@BindList("ids") List<String> ids);

    /** Every stored reference to these entities, at entity and column level. */
    default List<ReferenceRow> findByTargets(List<String> targetIds) {
      return nullOrEmpty(targetIds)
          ? List.of()
          : EntityDAO.queryInChunks(targetIds, this::findByTargetsInternal);
    }

    @SqlQuery(
        "SELECT COUNT(*) FROM custom_property_reference WHERE id IN (<ids>) AND columnKey = '' "
            + "AND propertyName = :propertyName")
    long countEntityLevel(
        @BindList("ids") List<String> holderIds, @Bind("propertyName") String propertyName);

    @SqlQuery(
        "SELECT COUNT(*) FROM custom_property_reference WHERE id IN (<ids>) AND columnKey <> ''")
    long countColumnLevel(@BindList("ids") List<String> holderIds);

    @SqlUpdate("DELETE FROM custom_property_reference WHERE id IN (<ids>)")
    void deleteByHoldersInternal(@BindList("ids") List<String> ids);

    default void deleteByHolders(List<String> holderIds) {
      if (!nullOrEmpty(holderIds)) {
        EntityDAO.updateInChunks(holderIds, this::deleteByHoldersInternal);
      }
    }

    /**
     * Holders of references to these entities, locking the rows a delete is about to remove. Plain
     * rows rather than DISTINCT, because Postgres does not allow DISTINCT with FOR UPDATE.
     */
    @SqlQuery("SELECT id FROM custom_property_reference WHERE targetId IN (<ids>) FOR UPDATE")
    List<String> lockHoldersOfTargetsInternal(@BindList("ids") List<String> ids);

    default List<String> lockHoldersOfTargets(List<String> targetIds) {
      return nullOrEmpty(targetIds)
          ? List.of()
          : EntityDAO.queryInChunks(targetIds, this::lockHoldersOfTargetsInternal);
    }

    @SqlUpdate("DELETE FROM custom_property_reference WHERE targetId IN (<ids>)")
    int deleteByTargetsInternal(@BindList("ids") List<String> ids);

    /** Rows removed, so a caller can skip follow-up work when nothing referenced the targets. */
    default int deleteByTargets(List<String> targetIds) {
      int removed = 0;
      for (List<String> chunk : Lists.partition(targetIds, 500)) {
        removed += deleteByTargetsInternal(chunk);
      }
      return removed;
    }

    @SqlUpdate("DELETE FROM custom_property_reference WHERE id = :id AND columnKey = :columnKey")
    void deleteColumn(@BindUUID("id") UUID id, @Bind("columnKey") String columnKey);

    @SqlUpdate(
        "DELETE FROM custom_property_reference WHERE holderType = :holderType "
            + "AND propertyName = :propertyName AND columnKey = ''")
    void deleteEntityLevelProperty(
        @Bind("holderType") String holderType, @Bind("propertyName") String propertyName);

    @SqlUpdate(
        "DELETE FROM custom_property_reference WHERE holderType = :holderType "
            + "AND propertyName = :propertyName AND columnKey <> ''")
    void deleteColumnLevelProperty(
        @Bind("holderType") String holderType, @Bind("propertyName") String propertyName);
  }

  /** One referenced entity of one custom-property value; {@code json} is the reference snapshot. */
  record ReferenceRow(
      String id,
      String columnKey,
      String propertyName,
      String targetId,
      String holderType,
      String targetType,
      int position,
      String json) {
    /** The table's primary key: one row per holder, column, property and target id. */
    String primaryKey() {
      return id + '\u0000' + columnKey + '\u0000' + propertyName + '\u0000' + targetId;
    }

    /** A reference is the same only if both its target id and type are. */
    String key() {
      return propertyName + '\u0000' + targetId + '\u0000' + targetType;
    }
  }

  class ReferenceRowMapper implements RowMapper<ReferenceRow> {
    @Override
    public ReferenceRow map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new ReferenceRow(
          rs.getString("id"),
          rs.getString("columnKey"),
          rs.getString("propertyName"),
          rs.getString("targetId"),
          rs.getString("holderType"),
          rs.getString("targetType"),
          rs.getInt("position"),
          rs.getString("json"));
    }
  }

  class EntityVersionPair {
    @Getter private final Double version;
    @Getter private final String entityJson;

    public EntityVersionPair(ExtensionRecord extensionRecord) {
      this.version = EntityUtil.getVersion(extensionRecord.extensionName());
      this.entityJson = extensionRecord.extensionJson();
    }
  }

  record ExtensionRecord(String extensionName, String extensionJson) {}

  record ExtensionKey(UUID id, String extension) {}

  class ExtensionKeyMapper implements RowMapper<ExtensionKey> {
    @Override
    public ExtensionKey map(final ResultSet rs, final StatementContext ctx) throws SQLException {
      return new ExtensionKey(UUID.fromString(rs.getString("id")), rs.getString("extension"));
    }
  }

  record ExtensionRecordWithId(UUID id, String extensionName, String extensionJson) {}

  class ExtensionMapper implements RowMapper<ExtensionRecord> {
    @Override
    public ExtensionRecord map(ResultSet rs, StatementContext ctx) throws SQLException {
      return new ExtensionRecord(rs.getString("extension"), rs.getString("json"));
    }
  }

  class ExtensionRecordWithIdMapper implements RowMapper<ExtensionRecordWithId> {
    @Override
    public ExtensionRecordWithId map(ResultSet rs, StatementContext ctx) throws SQLException {
      String id = rs.getString("id");
      String extensionName = rs.getString("extension");
      String extensionJson = rs.getString("json");
      return new ExtensionRecordWithId(UUID.fromString(id), extensionName, extensionJson);
    }
  }

  @Getter
  @Setter
  @Builder
  class ExtensionWithIdAndSchemaObject {
    private String id;
    private String extension;
    private String json;
    private String jsonschema;
  }

  class ExtensionWithIdAndSchemaRowMapper implements RowMapper<ExtensionWithIdAndSchemaObject> {
    @Override
    public ExtensionWithIdAndSchemaObject map(ResultSet rs, StatementContext ctx)
        throws SQLException {
      String id = rs.getString("id");
      String extensionName = rs.getString("extension");
      String extensionJson = rs.getString("json");
      String jsonSchema = rs.getString("jsonschema");
      return new ExtensionWithIdAndSchemaObject(id, extensionName, extensionJson, jsonSchema);
    }
  }

  @Getter
  @Builder
  class EntityRelationshipRecord {
    private UUID id;
    private String type;
    private String json;
  }

  @Getter
  @Builder
  class EntityRelationshipCount {
    private UUID id;
    private Integer count;
  }

  @Getter
  @Builder
  class EntityRelationshipObject {
    private String fromId;
    private String toId;
    private String fromEntity;
    private String toEntity;
    private int relation;
    private String relationType;
    private String json;
    private String jsonSchema;
  }

  /** An edge into a context memory from an entity that may anchor it. */
  record MemoryAnchorEdge(UUID fromId, String fromEntity, int relation) {}

  record OntologyRelationshipRow(
      UUID fromId,
      UUID toId,
      String fromEntity,
      String toEntity,
      int relation,
      String relationType,
      UUID relationshipId,
      UUID relationshipTypeId,
      String json) {}

  @Getter
  @Builder
  class ReportDataRow {
    private String rowNum;
    private ReportData reportData;
  }

  @Getter
  @Builder
  class QueryList {
    private String fqn;
    private Query query;
  }

  interface EntityRelationshipDAO {
    /** Map an {@link Include} filter to the trailing {@code deleted} SQL clause. */
    private static String deletedCondition(Include include) {
      String condition = "";
      if (include == null || include == Include.NON_DELETED) {
        condition = "AND deleted = FALSE";
      } else if (include == Include.DELETED) {
        condition = "AND deleted = TRUE";
      }
      return condition;
    }

    default void insert(UUID fromId, UUID toId, String fromEntity, String toEntity, int relation) {
      insert(fromId, toId, fromEntity, toEntity, relation, "", null);
    }

    default void insert(
        UUID fromId, UUID toId, String fromEntity, String toEntity, int relation, String json) {
      insert(fromId, toId, fromEntity, toEntity, relation, "", json);
    }

    default void bulkInsertToRelationship(
        UUID fromId, List<UUID> toIds, String fromEntity, String toEntity, int relation) {

      List<EntityRelationshipObject> insertToRelationship =
          toIds.stream()
              .map(
                  testCase ->
                      EntityRelationshipObject.builder()
                          .fromId(fromId.toString())
                          .toId(testCase.toString())
                          .fromEntity(fromEntity)
                          .toEntity(toEntity)
                          .relation(relation)
                          .build())
              .collect(Collectors.toList());

      bulkInsertTo(insertToRelationship);
    }

    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE entity_relationship SET fromId = :newFromId "
                + "WHERE fromId = :oldFromId AND fromEntity = :fromEntity AND toEntity = :toEntity "
                + "AND relation = :relation AND JSON_EXTRACT(json, '$.inherited') = TRUE "
                + "AND toId IN (<toIds>)",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE entity_relationship SET fromId = :newFromId "
                + "WHERE fromId = :oldFromId AND fromEntity = :fromEntity AND toEntity = :toEntity "
                + "AND relation = :relation AND (json ->> 'inherited') = 'true' "
                + "AND toId IN (<toIds>)",
        connectionType = POSTGRES)
    int repointInheritedFrom(
        @BindUUID("oldFromId") UUID oldFromId,
        @BindUUID("newFromId") UUID newFromId,
        @Bind("fromEntity") String fromEntity,
        @Bind("toEntity") String toEntity,
        @Bind("relation") int relation,
        @BindList("toIds") List<String> toIds);

    /**
     * A page of the entities reachable from {@code fromId}, ordered stably so the caller can walk
     * them without holding every id in memory. Used to re-index in batches after a bulk
     * relationship change.
     */
    @SqlQuery(
        "SELECT toId FROM entity_relationship "
            + "WHERE fromId = :fromId AND fromEntity = :fromEntity AND toEntity = :toEntity "
            + "AND relation = :relation ORDER BY toId LIMIT :limit OFFSET :offset")
    List<String> findToIdsPaged(
        @BindUUID("fromId") UUID fromId,
        @Bind("fromEntity") String fromEntity,
        @Bind("toEntity") String toEntity,
        @Bind("relation") int relation,
        @Bind("limit") int limit,
        @Bind("offset") int offset);

    /**
     * Repoints relationships inherited from {@code oldFromId} onto {@code newFromId}, scoped to
     * the entities reachable from {@code viaFromId} by {@code viaRelation}, and leaving rows the
     * user set explicitly (no inherited marker) untouched.
     *
     * <p>Scoped by a join rather than by an id list so that reclassifying a test definition that
     * backs a hundred thousand test cases costs one statement and no heap: the alternative is
     * reading every affected id into memory purely to send it back in an IN clause.
     */
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE entity_relationship er "
                + "JOIN entity_relationship via ON via.toId = er.toId AND via.toEntity = :toEntity "
                + "AND via.fromId = :viaFromId AND via.fromEntity = :viaFromEntity "
                + "AND via.relation = :viaRelation "
                + "SET er.fromId = :newFromId "
                + "WHERE er.fromId = :oldFromId AND er.fromEntity = :fromEntity "
                + "AND er.relation = :relation AND JSON_EXTRACT(er.json, '$.inherited') = TRUE",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE entity_relationship er SET fromId = :newFromId "
                + "FROM entity_relationship via "
                + "WHERE via.toId = er.toId AND via.toEntity = :toEntity "
                + "AND via.fromId = :viaFromId AND via.fromEntity = :viaFromEntity "
                + "AND via.relation = :viaRelation "
                + "AND er.fromId = :oldFromId AND er.fromEntity = :fromEntity "
                + "AND er.relation = :relation AND (er.json ->> 'inherited') = 'true'",
        connectionType = POSTGRES)
    int repointInheritedVia(
        @BindUUID("oldFromId") UUID oldFromId,
        @BindUUID("newFromId") UUID newFromId,
        @Bind("fromEntity") String fromEntity,
        @Bind("toEntity") String toEntity,
        @Bind("relation") int relation,
        @BindUUID("viaFromId") UUID viaFromId,
        @Bind("viaFromEntity") String viaFromEntity,
        @Bind("viaRelation") int viaRelation);

    /**
     * Creates inherited relationships for entities reachable from {@code viaFromId} that have no
     * relationship of this kind yet. The counterpart of {@link #repointInheritedVia} for a parent
     * going from no value to one: there is nothing to repoint, the rows have to be created.
     *
     * <p>The anti-join is what keeps it safe to re-run and what stops it overwriting a value the
     * user set on the child itself — such a child already has a row and is skipped.
     */
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO entity_relationship "
                + "(fromId, toId, fromEntity, toEntity, relation, relationType, deleted, json) "
                + "SELECT :newFromId, via.toId, :fromEntity, :toEntity, :relation, '', FALSE, "
                + "JSON_OBJECT('inherited', TRUE) "
                + "FROM entity_relationship via "
                + "LEFT JOIN entity_relationship existing ON existing.toId = via.toId "
                + "AND existing.toEntity = :toEntity AND existing.fromEntity = :fromEntity "
                + "AND existing.relation = :relation "
                + "WHERE via.fromId = :viaFromId AND via.fromEntity = :viaFromEntity "
                + "AND via.toEntity = :toEntity AND via.relation = :viaRelation "
                + "AND existing.toId IS NULL",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO entity_relationship "
                + "(fromId, toId, fromEntity, toEntity, relation, relationType, deleted, json) "
                + "SELECT :newFromId, via.toId, :fromEntity, :toEntity, :relation, '', FALSE, "
                + "'{\"inherited\": true}'::jsonb "
                + "FROM entity_relationship via "
                + "LEFT JOIN entity_relationship existing ON existing.toId = via.toId "
                + "AND existing.toEntity = :toEntity AND existing.fromEntity = :fromEntity "
                + "AND existing.relation = :relation "
                + "WHERE via.fromId = :viaFromId AND via.fromEntity = :viaFromEntity "
                + "AND via.toEntity = :toEntity AND via.relation = :viaRelation "
                + "AND existing.toId IS NULL",
        connectionType = POSTGRES)
    int addInheritedVia(
        @BindUUID("newFromId") UUID newFromId,
        @Bind("fromEntity") String fromEntity,
        @Bind("toEntity") String toEntity,
        @Bind("relation") int relation,
        @BindUUID("viaFromId") UUID viaFromId,
        @Bind("viaFromEntity") String viaFromEntity,
        @Bind("viaRelation") int viaRelation);

    /** The {@link #repointInheritedVia} counterpart for when there is no new parent to point at. */
    @ConnectionAwareSqlUpdate(
        value =
            "DELETE er FROM entity_relationship er "
                + "JOIN entity_relationship via ON via.toId = er.toId AND via.toEntity = :toEntity "
                + "AND via.fromId = :viaFromId AND via.fromEntity = :viaFromEntity "
                + "AND via.relation = :viaRelation "
                + "WHERE er.fromId = :oldFromId AND er.fromEntity = :fromEntity "
                + "AND er.relation = :relation AND JSON_EXTRACT(er.json, '$.inherited') = TRUE",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "DELETE FROM entity_relationship er USING entity_relationship via "
                + "WHERE via.toId = er.toId AND via.toEntity = :toEntity "
                + "AND via.fromId = :viaFromId AND via.fromEntity = :viaFromEntity "
                + "AND via.relation = :viaRelation "
                + "AND er.fromId = :oldFromId AND er.fromEntity = :fromEntity "
                + "AND er.relation = :relation AND (er.json ->> 'inherited') = 'true'",
        connectionType = POSTGRES)
    int removeInheritedVia(
        @BindUUID("oldFromId") UUID oldFromId,
        @Bind("fromEntity") String fromEntity,
        @Bind("toEntity") String toEntity,
        @Bind("relation") int relation,
        @BindUUID("viaFromId") UUID viaFromId,
        @Bind("viaFromEntity") String viaFromEntity,
        @Bind("viaRelation") int viaRelation);

    default void bulkRemoveToRelationship(
        UUID fromId, List<UUID> toIds, String fromEntity, String toEntity, int relation) {

      List<String> toIdsAsString = toIds.stream().map(UUID::toString).toList();
      EntityDAO.updateInChunks(
          toIdsAsString, chunk -> bulkRemoveTo(fromId, chunk, fromEntity, toEntity, relation));
    }

    default void bulkRemoveFromRelationship(
        List<UUID> fromIds, UUID toId, String fromEntity, String toEntity, int relation) {

      List<String> fromIdsAsString = fromIds.stream().map(UUID::toString).toList();
      EntityDAO.updateInChunks(
          fromIdsAsString, chunk -> bulkRemoveFrom(chunk, toId, fromEntity, toEntity, relation));
    }

    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO entity_relationship(fromId, toId, fromEntity, toEntity, relation, relationType, json) "
                + "VALUES (:fromId, :toId, :fromEntity, :toEntity, :relation, :relationType, :json) "
                + "ON DUPLICATE KEY UPDATE json = :json",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO entity_relationship(fromId, toId, fromEntity, toEntity, relation, relationType, json) VALUES "
                + "(:fromId, :toId, :fromEntity, :toEntity, :relation, :relationType, (:json :: jsonb)) "
                + "ON CONFLICT (fromId, toId, relation, relationType) DO UPDATE SET json = EXCLUDED.json",
        connectionType = POSTGRES)
    void insert(
        @BindUUID("fromId") UUID fromId,
        @BindUUID("toId") UUID toId,
        @Bind("fromEntity") String fromEntity,
        @Bind("toEntity") String toEntity,
        @Bind("relation") int relation,
        @Bind("relationType") String relationType,
        @BindJson("json") String json);

    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO entity_relationship(fromId, toId, fromEntity, toEntity, relation, "
                + "relationType, relationshipId, relationshipTypeId, json) VALUES "
                + "(:fromId, :toId, :fromEntity, :toEntity, :relation, :relationType, "
                + ":relationshipId, :relationshipTypeId, :json) ON DUPLICATE KEY UPDATE "
                + "relationshipId = VALUES(relationshipId), "
                + "relationshipTypeId = VALUES(relationshipTypeId), json = VALUES(json)",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO entity_relationship(fromId, toId, fromEntity, toEntity, relation, "
                + "relationType, relationshipId, relationshipTypeId, json) VALUES "
                + "(:fromId, :toId, :fromEntity, :toEntity, :relation, :relationType, "
                + ":relationshipId, :relationshipTypeId, (:json :: jsonb)) "
                + "ON CONFLICT (fromId, toId, relation, relationType) DO UPDATE SET "
                + "relationshipId = EXCLUDED.relationshipId, "
                + "relationshipTypeId = EXCLUDED.relationshipTypeId, json = EXCLUDED.json",
        connectionType = POSTGRES)
    void insertOntologyRelationship(
        @BindUUID("fromId") UUID fromId,
        @BindUUID("toId") UUID toId,
        @Bind("fromEntity") String fromEntity,
        @Bind("toEntity") String toEntity,
        @Bind("relation") int relation,
        @Bind("relationType") String relationType,
        @BindUUID("relationshipId") UUID relationshipId,
        @BindUUID("relationshipTypeId") UUID relationshipTypeId,
        @BindJson("json") String json);

    default void insertOntologyRelationship(OntologyRelationshipRow relationship) {
      insertOntologyRelationship(
          relationship.fromId(),
          relationship.toId(),
          relationship.fromEntity(),
          relationship.toEntity(),
          relationship.relation(),
          relationship.relationType(),
          relationship.relationshipId(),
          relationship.relationshipTypeId(),
          relationship.json());
    }

    @ConnectionAwareSqlUpdate(
        value =
            "INSERT IGNORE INTO entity_relationship(fromId, toId, fromEntity, toEntity, relation) VALUES <values>",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO entity_relationship(fromId, toId, fromEntity, toEntity, relation) VALUES <values>"
                + "ON CONFLICT DO NOTHING",
        connectionType = POSTGRES)
    void bulkInsertTo(
        @BindBeanList(
                value = "values",
                propertyNames = {"fromId", "toId", "fromEntity", "toEntity", "relation"})
            List<EntityRelationshipObject> values);

    @ConnectionAwareSqlUpdate(
        value =
            "INSERT IGNORE INTO entity_relationship (fromId, toId, fromEntity, toEntity, relation) "
                + "SELECT :fromId, t.id, :fromEntity, :toEntity, :relation "
                + "FROM <table> t",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO entity_relationship (fromId, toId, fromEntity, toEntity, relation) "
                + "SELECT :fromId, t.id, :fromEntity, :toEntity, :relation "
                + "FROM <table> t "
                + "ON CONFLICT DO NOTHING",
        connectionType = POSTGRES)
    void bulkInsertAllToRelationship(
        @BindUUID("fromId") UUID fromId,
        @Bind("fromEntity") String fromEntity,
        @Bind("toEntity") String toEntity,
        @Bind("relation") int relation,
        @Define("table") String table);

    @ConnectionAwareSqlUpdate(
        value =
            "INSERT IGNORE INTO entity_relationship (fromId, toId, fromEntity, toEntity, relation) "
                + "SELECT :fromId, t.id, :fromEntity, :toEntity, :relation "
                + "FROM <table> t "
                + "WHERE t.id NOT IN (<exclusionIds>)",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO entity_relationship (fromId, toId, fromEntity, toEntity, relation) "
                + "SELECT :fromId, t.id, :fromEntity, :toEntity, :relation "
                + "FROM <table> t "
                + "WHERE t.id NOT IN (<exclusionIds>) "
                + "ON CONFLICT DO NOTHING",
        connectionType = POSTGRES)
    void bulkInsertAllToRelationshipWithExclusions(
        @BindList("exclusionIds") List<String> excludedIds,
        @BindUUID("fromId") UUID fromId,
        @Bind("fromEntity") String fromEntity,
        @Bind("toEntity") String toEntity,
        @Bind("relation") int relation,
        @Define("table") String table);

    @SqlUpdate(
        value =
            "DELETE FROM entity_relationship WHERE fromId = :fromId "
                + "AND fromEntity = :fromEntity AND toId IN (<toIds>) "
                + "AND toEntity = :toEntity AND relation = :relation")
    void bulkRemoveTo(
        @BindUUID("fromId") UUID fromId,
        @BindList("toIds") List<String> toIds,
        @Bind("fromEntity") String fromEntity,
        @Bind("toEntity") String toEntity,
        @Bind("relation") int relation);

    @SqlUpdate(
        "DELETE FROM entity_relationship "
            + "WHERE fromEntity = :fromEntity "
            + "AND fromId IN (<fromIds>) "
            + "AND toEntity = :toEntity "
            + "AND relation = :relation "
            + "AND toId = :toId")
    void bulkRemoveFrom(
        @BindList("fromIds") List<String> fromIds,
        @BindUUID("toId") UUID toId,
        @Bind("fromEntity") String fromEntity,
        @Bind("toEntity") String toEntity,
        @Bind("relation") int relation);

    @SqlUpdate(
        "UPDATE entity_relationship "
            + "SET fromId = :newFromId "
            + "WHERE fromId = :oldFromId "
            + "AND fromEntity = :fromEntity "
            + "AND toEntity = :toEntity "
            + "AND relation = :relation "
            + "AND toId IN (<toIds>)")
    void bulkUpdateFromIdInternal(
        @BindUUID("oldFromId") UUID oldFromId,
        @BindUUID("newFromId") UUID newFromId,
        @BindList("toIds") List<String> toIds,
        @Bind("fromEntity") String fromEntity,
        @Bind("toEntity") String toEntity,
        @Bind("relation") int relation);

    default void bulkUpdateFromId(
        UUID oldFromId,
        UUID newFromId,
        List<String> toIds,
        String fromEntity,
        String toEntity,
        int relation) {
      EntityDAO.updateInChunks(
          toIds,
          chunk ->
              bulkUpdateFromIdInternal(
                  oldFromId, newFromId, chunk, fromEntity, toEntity, relation));
    }

    //
    // Find to operations
    //
    @SqlQuery(
        "SELECT toId, toEntity, json FROM entity_relationship "
            + "WHERE fromId = :fromId AND fromEntity = :fromEntity "
            + "AND relation IN (<relation>) AND deleted = FALSE")
    @RegisterRowMapper(ToRelationshipMapper.class)
    List<EntityRelationshipRecord> findTo(
        @BindUUID("fromId") UUID fromId,
        @Bind("fromEntity") String fromEntity,
        @BindList("relation") List<Integer> relation);

    @SqlQuery(
        "SELECT * FROM entity_relationship er1 JOIN entity_relationship er2  ON er1.toId = er2.toId WHERE er1.relation = 10 AND er1.fromEntity = 'domain' AND er2.fromId = :fromId AND er2.fromEntity = :fromEntity AND er2.relation = 13")
    @RegisterRowMapper(RelationshipObjectMapper.class)
    List<EntityRelationshipObject> findDownstreamDomains(
        @BindUUID("fromId") UUID fromId, @Bind("fromEntity") String fromEntity);

    @SqlQuery(
        "SELECT * FROM entity_relationship er1 JOIN entity_relationship er2  ON er1.toId = er2.fromId WHERE er1.relation = 10 AND er1.fromEntity = 'domain' AND er2.toId = :toId AND er2.toEntity = :toEntity AND er2.relation = 13")
    @RegisterRowMapper(RelationshipObjectMapper.class)
    List<EntityRelationshipObject> findUpstreamDomains(
        @BindUUID("toId") UUID toId, @Bind("toEntity") String toEntity);

    @SqlQuery(
        "select count(*) from entity_relationship where fromId in (select toId from entity_relationship where fromId = :fromDomainId and fromEntity = 'domain' and relation = 10) AND toId in (select toId from entity_relationship where fromId = :toDomainId and fromEntity = 'domain' and relation = 10) and relation = 13")
    Integer countDomainChildAssets(
        @BindUUID("fromDomainId") UUID fromDomainId, @BindUUID("toDomainId") UUID toId);

    @SqlQuery(
        "SELECT * FROM entity_relationship er1 JOIN entity_relationship er2  ON er1.toId = er2.toId WHERE er1.relation = 10 AND er1.fromEntity = 'dataProduct' AND er2.fromId = :fromId AND er2.fromEntity = :fromEntity AND er2.relation = 13")
    @RegisterRowMapper(RelationshipObjectMapper.class)
    List<EntityRelationshipObject> findDownstreamDataProducts(
        @BindUUID("fromId") UUID fromId, @Bind("fromEntity") String fromEntity);

    @SqlQuery(
        "SELECT * FROM entity_relationship er1 JOIN entity_relationship er2  ON er1.toId = er2.fromId WHERE er1.relation = 10 AND er1.fromEntity = 'dataProduct' AND er2.toId = :toId AND er2.toEntity = :toEntity AND er2.relation = 13")
    @RegisterRowMapper(RelationshipObjectMapper.class)
    List<EntityRelationshipObject> findUpstreamDataProducts(
        @BindUUID("toId") UUID toId, @Bind("toEntity") String toEntity);

    @SqlQuery(
        "select count(*) from entity_relationship where fromId in (select toId from entity_relationship where fromId = :fromDataProductId and fromEntity = 'dataProduct' and relation = 10) AND toId in (select toId from entity_relationship where fromId = :toDataProductId and fromEntity = 'dataProduct' and relation = 10) and relation = 13")
    Integer countDataProductsChildAssets(
        @BindUUID("fromDataProductId") UUID fromDataProductId,
        @BindUUID("toDataProductId") UUID toDataProductId);

    default List<EntityRelationshipRecord> findTo(UUID fromId, String fromEntity, int relation) {
      return findTo(fromId, fromEntity, List.of(relation));
    }

    @SqlQuery(
        "SELECT fromId, toId, fromEntity, toEntity, relation, json, jsonSchema "
            + "FROM entity_relationship "
            + "WHERE fromId IN (<fromIds>) "
            + "AND relation = :relation "
            + "AND fromEntity = :fromEntityType "
            + "AND toEntity = :toEntityType "
            + "AND deleted = FALSE")
    @UseRowMapper(RelationshipObjectMapper.class)
    List<EntityRelationshipObject> findToBatchByFromAndToEntityInternal(
        @BindList("fromIds") List<String> fromIds,
        @Bind("relation") int relation,
        @Bind("fromEntityType") String fromEntityType,
        @Bind("toEntityType") String toEntityType);

    default List<EntityRelationshipObject> findToBatch(
        List<String> fromIds, int relation, String fromEntityType, String toEntityType) {
      return EntityDAO.queryInChunks(
          fromIds,
          chunk ->
              findToBatchByFromAndToEntityInternal(chunk, relation, fromEntityType, toEntityType));
    }

    @SqlQuery(
        "SELECT fromId, toId, fromEntity, toEntity, relation, json, jsonSchema "
            + "FROM entity_relationship "
            + "WHERE fromId IN (<fromIds>) "
            + "AND relation = :relation "
            + "AND toEntity = :toEntityType "
            + "AND deleted = FALSE")
    @UseRowMapper(RelationshipObjectMapper.class)
    List<EntityRelationshipObject> findToBatchByToEntityInternal(
        @BindList("fromIds") List<String> fromIds,
        @Bind("relation") int relation,
        @Bind("toEntityType") String toEntityType);

    default List<EntityRelationshipObject> findToBatch(
        List<String> fromIds, int relation, String toEntityType) {
      return EntityDAO.queryInChunks(
          fromIds, chunk -> findToBatchByToEntityInternal(chunk, relation, toEntityType));
    }

    /**
     * The distinct (entity, relation) pairs among {@code fromIds} with a live edge of one of {@code
     * relations} into a context memory, one row per pair however many memories it points at. The
     * target type is a literal so that PostgreSQL can use idx_entity_relationship_memory_anchor;
     * MySQL serves the query from idx_entity_rel_cascade. Without either, a pinned domain or team
     * would scan one edge per asset or user it holds.
     */
    @SqlQuery(
        "SELECT DISTINCT fromId, fromEntity, relation "
            + "FROM entity_relationship "
            + "WHERE fromId IN (<fromIds>) "
            + "AND relation IN (<relations>) "
            + "AND toEntity = 'contextMemory' "
            + "AND deleted = FALSE")
    @UseRowMapper(MemoryAnchorEdgeMapper.class)
    List<MemoryAnchorEdge> findMemoryAnchorEdges(
        @BindList("fromIds") List<String> fromIds, @BindList("relations") List<Integer> relations);

    @SqlQuery(
        "SELECT fromId, toId, fromEntity, toEntity, relation, json, jsonSchema "
            + "FROM entity_relationship "
            + "WHERE fromId IN (<fromIds>) "
            + "AND relation = :relation "
            + "AND toEntity = :toEntityType "
            + "<cond>")
    @UseRowMapper(RelationshipObjectMapper.class)
    List<EntityRelationshipObject> findToBatchWithCondition(
        @BindList("fromIds") List<String> fromIds,
        @Bind("relation") int relation,
        @Bind("toEntityType") String toEntityType,
        @Define("cond") String condition);

    default List<EntityRelationshipObject> findToBatch(
        List<String> fromIds, int relation, String toEntityType, Include include) {
      String condition = deletedCondition(include);
      return EntityDAO.queryInChunks(
          fromIds, chunk -> findToBatchWithCondition(chunk, relation, toEntityType, condition));
    }

    @SqlQuery(
        "SELECT fromId, toId, fromEntity, toEntity, relation, json, jsonSchema "
            + "FROM entity_relationship "
            + "WHERE fromId IN (<fromIds>) "
            + "AND relation = :relation "
            + "AND fromEntity = :fromEntityType "
            + "AND toEntity = :toEntityType "
            + "<cond>")
    @UseRowMapper(RelationshipObjectMapper.class)
    List<EntityRelationshipObject> findToBatchWithCondition(
        @BindList("fromIds") List<String> fromIds,
        @Bind("relation") int relation,
        @Bind("fromEntityType") String fromEntityType,
        @Bind("toEntityType") String toEntityType,
        @Define("cond") String condition);

    default List<EntityRelationshipObject> findToBatch(
        List<String> fromIds,
        String fromEntityType,
        String toEntityType,
        int relation,
        Include include) {
      String condition = deletedCondition(include);
      return EntityDAO.queryInChunks(
          fromIds,
          chunk ->
              findToBatchWithCondition(chunk, relation, fromEntityType, toEntityType, condition));
    }

    @SqlQuery(
        "SELECT fromId, toId, fromEntity, toEntity, relation, json, jsonSchema "
            + "FROM entity_relationship "
            + "WHERE fromId IN (<fromIds>) "
            + "AND relation = :relation "
            + "<cond>")
    @UseRowMapper(RelationshipObjectMapper.class)
    List<EntityRelationshipObject> findToBatchAllTypesWithCondition(
        @BindList("fromIds") List<String> fromIds,
        @Bind("relation") int relation,
        @Define("cond") String condition);

    default List<EntityRelationshipObject> findToBatchAllTypes(
        List<String> fromIds, int relation, Include include) {
      String condition = deletedCondition(include);
      return EntityDAO.queryInChunks(
          fromIds, chunk -> findToBatchAllTypesWithCondition(chunk, relation, condition));
    }

    @SqlQuery(
        "SELECT fromId, toId, fromEntity, toEntity, relation, json, jsonSchema "
            + "FROM entity_relationship "
            + "WHERE fromId IN (<fromIds>) "
            + "AND relation IN (<relations>) "
            + "<cond>")
    @UseRowMapper(RelationshipObjectMapper.class)
    List<EntityRelationshipObject> findToBatchAllTypesWithRelationsCondition(
        @BindList("fromIds") List<String> fromIds,
        @BindList("relations") List<Integer> relations,
        @Define("cond") String condition);

    default List<EntityRelationshipObject> findToBatchAllTypes(
        List<String> fromIds, List<Integer> relations, Include include) {
      String condition = deletedCondition(include);
      return EntityDAO.queryInChunks(
          fromIds, chunk -> findToBatchAllTypesWithRelationsCondition(chunk, relations, condition));
    }

    @SqlQuery(
        "SELECT fromId, toId, fromEntity, toEntity, relation, json, jsonSchema "
            + "FROM entity_relationship "
            + "WHERE fromId IN (<fromIds>) "
            + "AND fromEntity = :fromEntity "
            + "AND relation IN (<relations>) "
            + "<cond>")
    @UseRowMapper(RelationshipObjectMapper.class)
    List<EntityRelationshipObject> findToBatchWithRelationsAndCondition(
        @BindList("fromIds") List<String> fromIds,
        @Bind("fromEntity") String fromEntity,
        @BindList("relations") List<Integer> relations,
        @Define("cond") String condition);

    default List<EntityRelationshipObject> findToBatchWithRelations(
        List<String> fromIds, String fromEntity, List<Integer> relations, Include include) {
      String condition = deletedCondition(include);
      return EntityDAO.queryInChunks(
          fromIds,
          chunk -> findToBatchWithRelationsAndCondition(chunk, fromEntity, relations, condition));
    }

    default List<EntityRelationshipObject> findToBatchWithRelations(
        List<String> fromIds, String fromEntity, List<Integer> relations) {
      return findToBatchWithRelations(fromIds, fromEntity, relations, Include.ALL);
    }

    @SqlQuery(
        "SELECT toId, toEntity, json FROM entity_relationship "
            + "WHERE fromId = :fromId AND fromEntity = :fromEntity AND relation = :relation "
            + "AND toEntity = :toEntity AND deleted = FALSE")
    @RegisterRowMapper(ToRelationshipMapper.class)
    List<EntityRelationshipRecord> findTo(
        @BindUUID("fromId") UUID fromId,
        @Bind("fromEntity") String fromEntity,
        @Bind("relation") int relation,
        @Bind("toEntity") String toEntity);

    @SqlQuery(
        "SELECT toId FROM entity_relationship  "
            + "WHERE fromId = :fromId AND fromEntity = :fromEntity AND relation = :relation "
            + "AND toEntity = :toEntity AND deleted = FALSE")
    @RegisterRowMapper(ToRelationshipMapper.class)
    List<UUID> findToIds(
        @BindUUID("fromId") UUID fromId,
        @Bind("fromEntity") String fromEntity,
        @Bind("relation") int relation,
        @Bind("toEntity") String toEntity);

    @SqlQuery(
        "SELECT toId FROM entity_relationship "
            + "WHERE fromId = :fromId AND fromEntity = :fromEntity AND relation = :relation "
            + "AND toEntity = :toEntity AND deleted = FALSE ORDER BY toId LIMIT :limit")
    List<String> findToIdsWithLimit(
        @BindUUID("fromId") UUID fromId,
        @Bind("fromEntity") String fromEntity,
        @Bind("relation") int relation,
        @Bind("toEntity") String toEntity,
        @Bind("limit") int limit);

    /** A page of {@link #findToIdsWithLimit}, the ids after {@code afterId} in id order. */
    @SqlQuery(
        "SELECT toId FROM entity_relationship "
            + "WHERE fromId = :fromId AND fromEntity = :fromEntity AND relation = :relation "
            + "AND toEntity = :toEntity AND deleted = FALSE AND toId > :afterId "
            + "ORDER BY toId LIMIT :limit")
    List<String> findToIdsAfter(
        @BindUUID("fromId") UUID fromId,
        @Bind("fromEntity") String fromEntity,
        @Bind("relation") int relation,
        @Bind("toEntity") String toEntity,
        @Bind("afterId") String afterId,
        @Bind("limit") int limit);

    @SqlQuery(
        "SELECT DISTINCT toId FROM entity_relationship "
            + "WHERE fromId = :tableId AND fromEntity = 'table' AND toEntity = 'query' "
            + "AND relation = :relation AND deleted = FALSE AND toId > :afterId "
            + "ORDER BY toId LIMIT :limit")
    List<String> findQueryIdsForTableAfter(
        @BindUUID("tableId") UUID tableId,
        @Bind("relation") int relation,
        @Bind("afterId") String afterId,
        @Bind("limit") int limit);

    @SqlQuery(
        "SELECT DISTINCT er.toId FROM entity_relationship er "
            + "INNER JOIN table_entity t ON t.id = er.fromId "
            + "WHERE t.fqnHash LIKE :prefix AND (t.deleted IS NULL OR t.deleted = FALSE) "
            + "AND er.fromEntity = 'table' AND er.toEntity = 'query' "
            + "AND er.relation = :relation AND er.deleted = FALSE AND er.toId > :afterId "
            + "ORDER BY er.toId LIMIT :limit")
    List<String> findQueryIdsForTableFqnPrefixAfter(
        @Bind("prefix") String prefix,
        @Bind("relation") int relation,
        @Bind("afterId") String afterId,
        @Bind("limit") int limit);

    @SqlQuery(
        "SELECT COUNT(*) FROM entity_relationship "
            + "WHERE fromId = :fromId AND toId = :toId AND fromEntity = :fromEntity AND toEntity = :toEntity AND relation = :relation")
    int existsRelationship(
        @BindUUID("fromId") UUID fromId,
        @BindUUID("toId") UUID toId,
        @Bind("fromEntity") String fromEntity,
        @Bind("toEntity") String toEntity,
        @Bind("relation") int relation);

    @SqlQuery(
        "SELECT fromId, COUNT(toId) FROM entity_relationship "
            + "WHERE fromId IN (<fromIds>) AND fromEntity = :fromEntity AND relation = :relation "
            + "AND toEntity = :toEntity AND deleted = FALSE "
            + "GROUP BY fromId")
    @RegisterRowMapper(ToRelationshipCountMapper.class)
    List<EntityRelationshipCount> countFindTo(
        @BindList("fromIds") List<String> fromIds,
        @Bind("fromEntity") String fromEntity,
        @Bind("relation") int relation,
        @Bind("toEntity") String toEntity);

    @SqlQuery(
        "SELECT toId, toEntity, json FROM entity_relationship "
            + "WHERE fromEntity = :fromEntity AND toEntity = :toEntity AND relation = :relation")
    @RegisterRowMapper(ToRelationshipMapper.class)
    List<EntityRelationshipRecord> findAllByEntityTypes(
        @Bind("fromEntity") String fromEntity,
        @Bind("toEntity") String toEntity,
        @Bind("relation") int relation);

    @SqlQuery(
        "SELECT MAX(rt.id) AS relationshipTypeId, "
            + "COALESCE(rt.name, NULLIF(er.relationType, ''), '"
            + DEFAULT_RELATION_TYPE
            + "') AS relationshipTypeName, COUNT(*) AS cnt "
            + "FROM entity_relationship er LEFT JOIN relationship_type_entity rt "
            + "ON rt.id = er.relationshipTypeId OR (er.relationshipTypeId IS NULL "
            + "AND rt.name = COALESCE(NULLIF(er.relationType, ''), '"
            + DEFAULT_RELATION_TYPE
            + "')) WHERE er.fromEntity = :fromEntity "
            + "AND er.toEntity = :toEntity AND er.relation = :relation "
            + "GROUP BY COALESCE(rt.name, NULLIF(er.relationType, ''), '"
            + DEFAULT_RELATION_TYPE
            + "') ORDER BY relationshipTypeName")
    @RegisterRowMapper(RelationTypeUsageCountMapper.class)
    List<RelationshipTypeUsage> countByRelationType(
        @Bind("fromEntity") String fromEntity,
        @Bind("toEntity") String toEntity,
        @Bind("relation") int relation);

    /**
     * Names compare binary on MySQL, as on Postgres, so a type never counts another's rows.
     * relationType takes the database character set, which can be utf8mb3 or latin1, where
     * utf8mb4_bin is not a valid collation, so it is converted to utf8mb4 first.
     */
    @ConnectionAwareSqlQuery(
        value =
            "SELECT COUNT(*) FROM entity_relationship WHERE fromEntity = :entity "
                + "AND toEntity = :entity AND relation = :relation "
                + "AND (relationshipTypeId = :relationshipTypeId "
                + "OR CONVERT(relationType USING utf8mb4) COLLATE utf8mb4_bin "
                + "= :relationshipTypeName)",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT COUNT(*) FROM entity_relationship WHERE fromEntity = :entity "
                + "AND toEntity = :entity AND relation = :relation "
                + "AND (relationshipTypeId = :relationshipTypeId "
                + "OR relationType = :relationshipTypeName)",
        connectionType = POSTGRES)
    int countRelationsOfType(
        @Bind("entity") String entity,
        @Bind("relation") int relation,
        @BindUUID("relationshipTypeId") UUID relationshipTypeId,
        @Bind("relationshipTypeName") String relationshipTypeName);

    @SqlQuery(
        "SELECT COUNT(toId) FROM entity_relationship WHERE fromId = :fromId AND fromEntity = :fromEntity "
            + "AND relation IN (<relation>) AND deleted = FALSE")
    @RegisterRowMapper(ToRelationshipMapper.class)
    int countFindTo(
        @BindUUID("fromId") UUID fromId,
        @Bind("fromEntity") String fromEntity,
        @BindList("relation") List<Integer> relation);

    @SqlQuery(
        "SELECT COUNT(*) FROM entity_relationship er "
            + "JOIN context_file cf ON er.toId = cf.id "
            + "WHERE er.fromId = :fromId AND er.fromEntity = :fromEntity AND er.relation = :relation "
            + "AND er.toEntity = :toEntity AND (cf.deleted = false OR cf.deleted IS NULL)")
    int countNonDeletedChildFiles(
        @BindUUID("fromId") UUID fromId,
        @Bind("fromEntity") String fromEntity,
        @Bind("relation") int relation,
        @Bind("toEntity") String toEntity);

    @SqlQuery(
        "SELECT er.fromId, COUNT(er.toId) FROM entity_relationship er "
            + "JOIN context_file cf ON er.toId = cf.id "
            + "WHERE er.fromId IN (<fromIds>) AND er.fromEntity = :fromEntity AND er.relation = :relation "
            + "AND er.toEntity = :toEntity AND (cf.deleted = false OR cf.deleted IS NULL) "
            + "GROUP BY er.fromId")
    @RegisterRowMapper(ToRelationshipCountMapper.class)
    List<EntityRelationshipCount> countNonDeletedChildFilesBatch(
        @BindList("fromIds") List<String> fromIds,
        @Bind("fromEntity") String fromEntity,
        @Bind("relation") int relation,
        @Bind("toEntity") String toEntity);

    @SqlQuery(
        "SELECT COUNT(*) FROM entity_relationship er "
            + "JOIN metric_entity me ON er.toId = me.id "
            + "WHERE er.fromId = :fromId AND er.fromEntity = 'metric' AND er.relation = :relation "
            + "AND er.toEntity = 'metric' AND er.deleted = FALSE "
            + "AND (me.deleted = false OR me.deleted IS NULL)")
    int countNonDeletedChildMetrics(
        @BindUUID("fromId") UUID fromId, @Bind("relation") int relation);

    @SqlQuery(
        "SELECT er.fromId, COUNT(er.toId) FROM entity_relationship er "
            + "JOIN metric_entity me ON er.toId = me.id "
            + "WHERE er.fromId IN (<fromIds>) AND er.fromEntity = 'metric' AND er.relation = :relation "
            + "AND er.toEntity = 'metric' AND er.deleted = FALSE "
            + "AND (me.deleted = false OR me.deleted IS NULL) "
            + "GROUP BY er.fromId")
    @RegisterRowMapper(ToRelationshipCountMapper.class)
    List<EntityRelationshipCount> countNonDeletedChildMetricsBatch(
        @BindList("fromIds") List<String> fromIds, @Bind("relation") int relation);

    @SqlQuery(
        "SELECT er.fromId, COUNT(er.toId) FROM entity_relationship er "
            + "JOIN test_case tc ON er.toId = tc.id "
            + "WHERE er.fromId IN (<fromIds>) AND er.fromEntity = :fromEntity AND er.relation = :relation "
            + "AND er.toEntity = :toEntity AND (tc.deleted = false OR tc.deleted IS NULL) "
            + "GROUP BY er.fromId")
    @RegisterRowMapper(ToRelationshipCountMapper.class)
    List<EntityRelationshipCount> countNonDeletedTestCasesBatch(
        @BindList("fromIds") List<String> fromIds,
        @Bind("fromEntity") String fromEntity,
        @Bind("relation") int relation,
        @Bind("toEntity") String toEntity);

    @SqlQuery(
        "SELECT toId, toEntity, json FROM entity_relationship WHERE fromId = :fromId AND fromEntity = :fromEntity "
            + "AND relation IN (<relation>) AND deleted = FALSE "
            + "ORDER BY toId LIMIT :limit OFFSET :offset")
    @RegisterRowMapper(ToRelationshipMapper.class)
    List<EntityRelationshipRecord> findToWithOffset(
        @BindUUID("fromId") UUID fromId,
        @Bind("fromEntity") String fromEntity,
        @BindList("relation") List<Integer> relation,
        @Bind("offset") int offset,
        @Bind("limit") int limit);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT toId, toEntity, json FROM entity_relationship "
                + "WHERE json->>'$.pipeline.id' = :fromId AND relation = :relation "
                + "UNION ALL "
                + "SELECT toId, toEntity, json FROM entity_relationship "
                + "WHERE fromId = :fromId AND relation = :relation "
                + "AND NOT (json->>'$.pipeline.id' <=> :fromId) "
                + "ORDER BY toId",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT toId, toEntity, json FROM entity_relationship "
                + "WHERE json->'pipeline'->>'id' = :fromId AND relation = :relation "
                + "UNION ALL "
                + "SELECT toId, toEntity, json FROM entity_relationship "
                + "WHERE fromId = :fromId AND relation = :relation "
                + "AND json->'pipeline'->>'id' IS DISTINCT FROM :fromId "
                + "ORDER BY toId",
        connectionType = POSTGRES)
    @RegisterRowMapper(ToRelationshipMapper.class)
    List<EntityRelationshipRecord> findToPipeline(
        @BindUUID("fromId") UUID fromId, @Bind("relation") int relation);

    //
    // Find from operations
    //
    @SqlQuery(
        "SELECT fromId, fromEntity, json FROM entity_relationship "
            + "WHERE toId = :toId AND toEntity = :toEntity AND relation = :relation "
            + "AND fromEntity = :fromEntity AND deleted = FALSE")
    @RegisterRowMapper(FromRelationshipMapper.class)
    List<EntityRelationshipRecord> findFrom(
        @BindUUID("toId") UUID toId,
        @Bind("toEntity") String toEntity,
        @Bind("relation") int relation,
        @Bind("fromEntity") String fromEntity);

    @SqlQuery(
        "SELECT fromId, toId, fromEntity, toEntity, relation, json, jsonSchema "
            + "FROM entity_relationship "
            + "WHERE toId IN (<toIds>) "
            + "AND relation = :relation "
            + "AND deleted = FALSE")
    @UseRowMapper(RelationshipObjectMapper.class)
    List<EntityRelationshipObject> findFromBatchByRelationInternal(
        @BindList("toIds") List<String> toIds, @Bind("relation") int relation);

    default List<EntityRelationshipObject> findFromBatch(List<String> toIds, int relation) {
      return EntityDAO.queryInChunks(
          toIds, chunk -> findFromBatchByRelationInternal(chunk, relation));
    }

    @SqlQuery(
        "SELECT fromId, toId, fromEntity, toEntity, relation, json, jsonSchema "
            + "FROM entity_relationship "
            + "WHERE toId IN (<toIds>) "
            + "AND relation = :relation "
            + "<cond>")
    @UseRowMapper(RelationshipObjectMapper.class)
    List<EntityRelationshipObject> findFromBatchWithCondition(
        @BindList("toIds") List<String> toIds,
        @Bind("relation") int relation,
        @Define("cond") String condition);

    default List<EntityRelationshipObject> findFromBatch(
        List<String> toIds, int relation, Include include) {
      String condition = deletedCondition(include);
      return EntityDAO.queryInChunks(
          toIds, chunk -> findFromBatchWithCondition(chunk, relation, condition));
    }

    @SqlQuery(
        "SELECT fromId, toId, fromEntity, toEntity, relation, json, jsonSchema "
            + "FROM entity_relationship "
            + "WHERE toId IN (<toIds>) "
            + "AND relation = :relation "
            + "AND fromEntity = :fromEntityType "
            + "<cond>")
    @UseRowMapper(RelationshipObjectMapper.class)
    List<EntityRelationshipObject> findFromBatchWithEntityTypeAndCondition(
        @BindList("toIds") List<String> toIds,
        @Bind("relation") int relation,
        @Bind("fromEntityType") String fromEntityType,
        @Define("cond") String condition);

    default List<EntityRelationshipObject> findFromBatch(
        List<String> toIds, int relation, String fromEntityType, Include include) {
      String condition = deletedCondition(include);
      return EntityDAO.queryInChunks(
          toIds,
          chunk ->
              findFromBatchWithEntityTypeAndCondition(chunk, relation, fromEntityType, condition));
    }

    @SqlQuery(
        "SELECT fromId, toId, fromEntity, toEntity, relation, json, jsonSchema "
            + "FROM entity_relationship "
            + "WHERE toId IN (<toIds>) "
            + "AND toEntity = :toEntityType "
            + "AND relation IN (<relations>) "
            + "<cond>")
    @UseRowMapper(RelationshipObjectMapper.class)
    List<EntityRelationshipObject> findFromBatchWithRelationsAndCondition(
        @BindList("toIds") List<String> toIds,
        @Bind("toEntityType") String toEntityType,
        @BindList("relations") List<Integer> relations,
        @Define("cond") String condition);

    default List<EntityRelationshipObject> findFromBatchWithRelations(
        List<String> toIds, String toEntityType, List<Integer> relations, Include include) {
      String condition = deletedCondition(include);
      return EntityDAO.queryInChunks(
          toIds,
          chunk ->
              findFromBatchWithRelationsAndCondition(chunk, toEntityType, relations, condition));
    }

    default List<EntityRelationshipObject> findFromBatchWithRelations(
        List<String> toIds, String toEntityType, List<Integer> relations) {
      return findFromBatchWithRelations(toIds, toEntityType, relations, Include.ALL);
    }

    @SqlQuery(
        "SELECT fromId, toId, fromEntity, toEntity, relation, json, jsonSchema "
            + "FROM entity_relationship "
            + "WHERE toId IN (<toIds>) "
            + "AND relation = :relation "
            + "AND fromEntity = :fromEntityType  "
            + "AND deleted = FALSE")
    @UseRowMapper(RelationshipObjectMapper.class)
    List<EntityRelationshipObject> findFromBatchByFromEntityInternal(
        @BindList("toIds") List<String> toIds,
        @Bind("relation") int relation,
        @Bind("fromEntityType") String fromEntityType);

    default List<EntityRelationshipObject> findFromBatch(
        List<String> toIds, int relation, String fromEntityType) {
      return EntityDAO.queryInChunks(
          toIds, chunk -> findFromBatchByFromEntityInternal(chunk, relation, fromEntityType));
    }

    @SqlQuery(
        "SELECT fromId, toId, fromEntity, toEntity, relation, json, jsonSchema "
            + "FROM entity_relationship "
            + "WHERE toId IN (<toIds>) "
            + "AND relation = :relation "
            + "AND toEntity = :toEntityType "
            + "AND deleted = FALSE")
    @UseRowMapper(RelationshipObjectMapper.class)
    List<EntityRelationshipObject> findFromBatchByToEntityInternal(
        @BindList("toIds") List<String> toIds,
        @Bind("toEntityType") String toEntityType,
        @Bind("relation") int relation);

    default List<EntityRelationshipObject> findFromBatch(
        List<String> toIds, String toEntityType, int relation) {
      return EntityDAO.queryInChunks(
          toIds, chunk -> findFromBatchByToEntityInternal(chunk, toEntityType, relation));
    }

    @SqlQuery(
        "SELECT fromId, fromEntity, json FROM entity_relationship "
            + "WHERE toId = :toId AND toEntity = :toEntity AND relation = :relation "
            + "AND deleted = FALSE")
    @RegisterRowMapper(FromRelationshipMapper.class)
    List<EntityRelationshipRecord> findFrom(
        @BindUUID("toId") UUID toId,
        @Bind("toEntity") String toEntity,
        @Bind("relation") int relation);

    /**
     * Locking counterpart of {@link #findFrom(UUID, String, int)}. The {@code FOR UPDATE} read is a
     * current read that bypasses the transaction's consistent-read snapshot (under MySQL REPEATABLE
     * READ a plain {@code findFrom} would keep returning the snapshot anchored at the transaction's
     * first read, even after a {@code FOR UPDATE} row lock on the parent entity), so a locked
     * read-modify-write sees the latest committed edges and serializes against concurrent edge
     * writers. Must run inside an enclosing transaction.
     */
    @SqlQuery(
        "SELECT fromId, fromEntity, json FROM entity_relationship "
            + "WHERE toId = :toId AND toEntity = :toEntity AND relation = :relation "
            + "AND deleted = FALSE FOR UPDATE")
    @RegisterRowMapper(FromRelationshipMapper.class)
    List<EntityRelationshipRecord> findFromForUpdate(
        @BindUUID("toId") UUID toId,
        @Bind("toEntity") String toEntity,
        @Bind("relation") int relation);

    // Fetch relationships for specific relation types (TO direction: others -> entity)
    // Used for owners, followers, domains, dataProducts, reviewers
    @SqlQuery(
        "SELECT fromId, toId, fromEntity, toEntity, relation, json, jsonSchema "
            + "FROM entity_relationship "
            + "WHERE toId = :entityId AND toEntity = :entityType "
            + "AND relation IN (<relations>) "
            + "<cond>")
    @UseRowMapper(RelationshipObjectMapper.class)
    List<EntityRelationshipObject> findToRelationshipsForEntityWithCondition(
        @BindUUID("entityId") UUID entityId,
        @Bind("entityType") String entityType,
        @BindList("relations") List<Integer> relations,
        @Define("cond") String condition);

    default List<EntityRelationshipObject> findToRelationshipsForEntity(
        UUID entityId, String entityType, List<Integer> relations, Include include) {
      String condition = deletedCondition(include);
      return findToRelationshipsForEntityWithCondition(entityId, entityType, relations, condition);
    }

    default List<EntityRelationshipObject> findToRelationshipsForEntity(
        UUID entityId, String entityType, List<Integer> relations) {
      return findToRelationshipsForEntity(entityId, entityType, relations, Include.ALL);
    }

    // Fetch relationships for specific relation types (FROM direction: entity -> others)
    // Used for children, experts
    @SqlQuery(
        "SELECT fromId, toId, fromEntity, toEntity, relation, json, jsonSchema "
            + "FROM entity_relationship "
            + "WHERE fromId = :entityId AND fromEntity = :entityType "
            + "AND relation IN (<relations>) "
            + "<cond>")
    @UseRowMapper(RelationshipObjectMapper.class)
    List<EntityRelationshipObject> findFromRelationshipsForEntityWithCondition(
        @BindUUID("entityId") UUID entityId,
        @Bind("entityType") String entityType,
        @BindList("relations") List<Integer> relations,
        @Define("cond") String condition);

    default List<EntityRelationshipObject> findFromRelationshipsForEntity(
        UUID entityId, String entityType, List<Integer> relations, Include include) {
      String condition = deletedCondition(include);
      return findFromRelationshipsForEntityWithCondition(
          entityId, entityType, relations, condition);
    }

    default List<EntityRelationshipObject> findFromRelationshipsForEntity(
        UUID entityId, String entityType, List<Integer> relations) {
      return findFromRelationshipsForEntity(entityId, entityType, relations, Include.ALL);
    }

    @SqlQuery(
        "SELECT fromId, toId, fromEntity, toEntity, relation, json, jsonSchema "
            + "FROM entity_relationship "
            + "WHERE toId IN (<toIds>) "
            + "AND relation = :relation "
            + "AND fromEntity = :fromEntityType "
            + "AND toEntity = :toEntityType "
            + "AND deleted = FALSE")
    @UseRowMapper(RelationshipObjectMapper.class)
    List<EntityRelationshipObject> findFromBatchByFromAndToEntityInternal(
        @BindList("toIds") List<String> toIds,
        @Bind("relation") int relation,
        @Bind("fromEntityType") String fromEntityType,
        @Bind("toEntityType") String toEntityType);

    default List<EntityRelationshipObject> findFromBatch(
        List<String> toIds, int relation, String fromEntityType, String toEntityType) {
      return EntityDAO.queryInChunks(
          toIds,
          chunk ->
              findFromBatchByFromAndToEntityInternal(
                  chunk, relation, fromEntityType, toEntityType));
    }

    @ConnectionAwareSqlQuery(
        value =
            "SELECT fromId, fromEntity, json FROM entity_relationship "
                + "WHERE json->>'$.pipeline.id' = :toId AND relation = :relation "
                + "UNION ALL "
                + "SELECT fromId, fromEntity, json FROM entity_relationship "
                + "WHERE toId = :toId AND relation = :relation "
                + "AND NOT (json->>'$.pipeline.id' <=> :toId) "
                + "ORDER BY fromId",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT fromId, fromEntity, json FROM entity_relationship "
                + "WHERE json->'pipeline'->>'id' = :toId AND relation = :relation "
                + "UNION ALL "
                + "SELECT fromId, fromEntity, json FROM entity_relationship "
                + "WHERE toId = :toId AND relation = :relation "
                + "AND json->'pipeline'->>'id' IS DISTINCT FROM :toId "
                + "ORDER BY fromId",
        connectionType = POSTGRES)
    @RegisterRowMapper(FromRelationshipMapper.class)
    List<EntityRelationshipRecord> findFromPipeline(
        @BindUUID("toId") UUID toId, @Bind("relation") int relation);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT toId, toEntity, fromId, fromEntity, relation, json, jsonSchema FROM entity_relationship "
                + "WHERE JSON_UNQUOTE(JSON_EXTRACT(json, '$.source')) = :source AND (toId = :toId AND toEntity = :toEntity) "
                + "AND relation = :relation ORDER BY fromId",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT toId, toEntity, fromId, fromEntity, relation, json, jsonSchema FROM entity_relationship "
                + "WHERE  json->>'source' = :source AND (toId = :toId AND toEntity = :toEntity) "
                + "AND relation = :relation ORDER BY fromId",
        connectionType = POSTGRES)
    @RegisterRowMapper(RelationshipObjectMapper.class)
    List<EntityRelationshipObject> findLineageBySource(
        @BindUUID("toId") UUID toId,
        @Bind("toEntity") String toEntity,
        @Bind("source") String source,
        @Bind("relation") int relation);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT toId, toEntity, fromId, fromEntity, relation, json, jsonSchema FROM entity_relationship "
                + "WHERE json->>'$.pipeline.id' = :toId AND relation = :relation "
                + "AND JSON_UNQUOTE(JSON_EXTRACT(json, '$.source')) = :source "
                + "UNION ALL "
                + "SELECT toId, toEntity, fromId, fromEntity, relation, json, jsonSchema FROM entity_relationship "
                + "WHERE toId = :toId AND relation = :relation "
                + "AND JSON_UNQUOTE(JSON_EXTRACT(json, '$.source')) = :source "
                + "AND NOT (json->>'$.pipeline.id' <=> :toId) ORDER BY toId",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT toId, toEntity, fromId, fromEntity, relation, json, jsonSchema FROM entity_relationship "
                + "WHERE json->'pipeline'->>'id' = :toId AND relation = :relation "
                + "AND json->>'source' = :source "
                + "UNION ALL "
                + "SELECT toId, toEntity, fromId, fromEntity, relation, json, jsonSchema FROM entity_relationship "
                + "WHERE toId = :toId AND relation = :relation AND json->>'source' = :source "
                + "AND json->'pipeline'->>'id' IS DISTINCT FROM :toId ORDER BY toId",
        connectionType = POSTGRES)
    @RegisterRowMapper(RelationshipObjectMapper.class)
    List<EntityRelationshipObject> findLineageBySourcePipeline(
        @BindUUID("toId") UUID toId,
        @Bind("toEntity") String toEntity,
        @Bind("source") String source,
        @Bind("relation") int relation);

    @SqlQuery(
        "SELECT count(*) FROM entity_relationship WHERE fromEntity = :fromEntity AND toEntity = :toEntity")
    int findIfAnyRelationExist(
        @Bind("fromEntity") String fromEntity, @Bind("toEntity") String toEntity);

    @SqlQuery(
        "SELECT json FROM entity_relationship WHERE fromId = :fromId "
            + " AND toId = :toId "
            + " AND relation = :relation ")
    String getRelation(
        @BindUUID("fromId") UUID fromId,
        @BindUUID("toId") UUID toId,
        @Bind("relation") int relation);

    @SqlQuery(
        "SELECT toId, toEntity, fromId, fromEntity, relation, json, jsonSchema FROM entity_relationship WHERE fromId = :fromId "
            + " AND toId = :toId "
            + " AND relation = :relation ")
    @RegisterRowMapper(RelationshipObjectMapper.class)
    EntityRelationshipObject getRecord(
        @BindUUID("fromId") UUID fromId,
        @BindUUID("toId") UUID toId,
        @Bind("relation") int relation);

    @SqlQuery(
        "SELECT EXISTS (SELECT 1 FROM entity_relationship "
            + "WHERE fromId = :fromId AND fromEntity = :fromEntity "
            + "AND toId = :toId AND toEntity = :toEntity "
            + "AND relation = :relation AND deleted = FALSE)")
    boolean exists(
        @BindUUID("fromId") UUID fromId,
        @Bind("fromEntity") String fromEntity,
        @BindUUID("toId") UUID toId,
        @Bind("toEntity") String toEntity,
        @Bind("relation") int relation);

    @SqlQuery(
        "SELECT fromId, toId, fromEntity, toEntity, relation, relationType, json, jsonSchema "
            + "FROM entity_relationship "
            + "WHERE fromId = :fromId AND toId = :toId "
            + "AND fromEntity = :entityType AND toEntity = :entityType "
            + "AND relation = :relation AND deleted = FALSE "
            + "UNION ALL "
            + "SELECT fromId, toId, fromEntity, toEntity, relation, relationType, json, jsonSchema "
            + "FROM entity_relationship "
            + "WHERE fromId = :toId AND toId = :fromId AND fromId <> toId "
            + "AND fromEntity = :entityType AND toEntity = :entityType "
            + "AND relation = :relation AND deleted = FALSE")
    @RegisterRowMapper(RelationshipWithTypeObjectMapper.class)
    List<EntityRelationshipObject> findBetween(
        @BindUUID("fromId") UUID fromId,
        @BindUUID("toId") UUID toId,
        @Bind("entityType") String entityType,
        @Bind("relation") int relation);

    @SqlQuery(
        "SELECT toId, toEntity, fromId, fromEntity, relation, json, jsonSchema FROM entity_relationship where relation = :relation ORDER BY fromId, toId LIMIT :limit OFFSET :offset")
    @RegisterRowMapper(RelationshipObjectMapper.class)
    List<EntityRelationshipObject> getRecordWithOffset(
        @Bind("relation") int relation, @Bind("offset") long offset, @Bind("limit") int limit);

    @SqlQuery(
        "SELECT toId, toEntity, fromId, fromEntity, relation, json, jsonSchema FROM entity_relationship ORDER BY fromId, toId LIMIT :limit OFFSET :offset")
    @RegisterRowMapper(RelationshipObjectMapper.class)
    List<EntityRelationshipObject> getAllRelationshipsPaginated(
        @Bind("offset") long offset, @Bind("limit") int limit);

    // Keyset (seek) pagination over the FULL primary key (fromId, toId, relation, relationType).
    // The whole PK is required for a strict total order: the same (fromId, toId, relation) tuple
    // can carry multiple rows that differ only in relationType (e.g. glossary-term RELATED_TO rows
    // with relationType 'synonym' and 'seeAlso'), so a shorter cursor would skip rows when a LIMIT
    // boundary lands inside such a group. Unlike OFFSET pagination this stays correct when rows are
    // deleted mid-scan, letting the relationship cleanup delete orphans batch-by-batch. Each page
    // must be a range read of the primary key, or every page re-reads the table up to the cursor:
    // Postgres makes that range only from a row comparison, MySQL only from the expanded OR form
    // (ADR:2026-11-11-a-composite-keyset-page-is-a-row-comparison-on-postgres-and-an-or-chain-on-mysql).
    // Seed the first page with fromId='', toId='', relation=-1, relationType=''.
    @ConnectionAwareSqlQuery(
        value =
            "SELECT toId, toEntity, fromId, fromEntity, relation, relationType, json, jsonSchema FROM entity_relationship "
                + "WHERE fromId > :fromId "
                + "   OR (fromId = :fromId AND toId > :toId) "
                + "   OR (fromId = :fromId AND toId = :toId AND relation > :relation) "
                + "   OR (fromId = :fromId AND toId = :toId AND relation = :relation AND relationType > :relationType) "
                + "ORDER BY fromId, toId, relation, relationType LIMIT :limit",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT toId, toEntity, fromId, fromEntity, relation, relationType, json, jsonSchema FROM entity_relationship "
                + "WHERE (fromId, toId, relation, relationType) > (:fromId, :toId, :relation, :relationType) "
                + "ORDER BY fromId, toId, relation, relationType LIMIT :limit",
        connectionType = POSTGRES)
    @RegisterRowMapper(RelationshipWithTypeObjectMapper.class)
    List<EntityRelationshipObject> getAllRelationshipsAfter(
        @Bind("fromId") String fromId,
        @Bind("toId") String toId,
        @Bind("relation") int relation,
        @Bind("relationType") String relationType,
        @Bind("limit") int limit);

    @SqlQuery("SELECT COUNT(*) FROM entity_relationship")
    long getTotalRelationshipCount();

    //
    // Delete Operations
    //
    @SqlUpdate(
        "DELETE from entity_relationship WHERE fromId = :fromId "
            + "AND fromEntity = :fromEntity AND toId = :toId AND toEntity = :toEntity "
            + "AND relation = :relation")
    int delete(
        @BindUUID("fromId") UUID fromId,
        @Bind("fromEntity") String fromEntity,
        @BindUUID("toId") UUID toId,
        @Bind("toEntity") String toEntity,
        @Bind("relation") int relation);

    @SqlUpdate(
        "DELETE FROM entity_relationship WHERE fromId = :fromId AND fromEntity = :fromEntity "
            + "AND toId = :toId AND toEntity = :toEntity AND relation = :relation "
            + "AND relationType = :relationType")
    int deleteWithRelationType(
        @BindUUID("fromId") UUID fromId,
        @Bind("fromEntity") String fromEntity,
        @BindUUID("toId") UUID toId,
        @Bind("toEntity") String toEntity,
        @Bind("relation") int relation,
        @Bind("relationType") String relationType);

    // Delete all the entity relationship fromID --- relation --> entity of type toEntity
    @SqlUpdate(
        "DELETE from entity_relationship WHERE fromId = :fromId AND fromEntity = :fromEntity "
            + "AND relation = :relation AND toEntity = :toEntity")
    void deleteFrom(
        @BindUUID("fromId") UUID fromId,
        @Bind("fromEntity") String fromEntity,
        @Bind("relation") int relation,
        @Bind("toEntity") String toEntity);

    // Delete all the entity relationship toId <-- relation --  entity of type fromEntity
    @SqlUpdate(
        "DELETE from entity_relationship WHERE toId = :toId AND toEntity = :toEntity AND relation = :relation "
            + "AND fromEntity = :fromEntity")
    void deleteTo(
        @BindUUID("toId") UUID toId,
        @Bind("toEntity") String toEntity,
        @Bind("relation") int relation,
        @Bind("fromEntity") String fromEntity);

    @SqlUpdate(
        "DELETE from entity_relationship WHERE toId = :toId AND toEntity = :toEntity AND relation = :relation")
    void deleteTo(
        @BindUUID("toId") UUID toId,
        @Bind("toEntity") String toEntity,
        @Bind("relation") int relation);

    @SqlUpdate(
        "DELETE FROM entity_relationship WHERE toId IN (<toIds>) "
            + "AND toEntity = :toEntity AND relation = :relation AND fromEntity = :fromEntity")
    void deleteToMany(
        @BindList("toIds") List<String> toIds,
        @Bind("toEntity") String toEntity,
        @Bind("relation") int relation,
        @Bind("fromEntity") String fromEntity);

    @SqlUpdate(
        "DELETE FROM entity_relationship WHERE toId IN (<toIds>) "
            + "AND toEntity = :toEntity AND relation = :relation")
    void deleteToMany(
        @BindList("toIds") List<String> toIds,
        @Bind("toEntity") String toEntity,
        @Bind("relation") int relation);

    @SqlUpdate(
        "DELETE FROM entity_relationship WHERE fromId IN (<fromIds>) "
            + "AND fromEntity = :fromEntity AND relation = :relation AND toEntity = :toEntity")
    void deleteFromMany(
        @BindList("fromIds") List<String> fromIds,
        @Bind("fromEntity") String fromEntity,
        @Bind("relation") int relation,
        @Bind("toEntity") String toEntity);

    @SqlUpdate(
        "DELETE FROM entity_relationship WHERE fromId IN (<fromIds>) "
            + "AND fromEntity = :fromEntity AND relation = :relation")
    void deleteFromMany(
        @BindList("fromIds") List<String> fromIds,
        @Bind("fromEntity") String fromEntity,
        @Bind("relation") int relation);

    // Optimized deleteAll implementation that splits OR query for better performance
    @Transaction
    default void deleteAll(UUID id, String entity) {
      // Split OR query into two separate deletes for better index usage
      deleteAllFrom(id, entity);
      deleteAllTo(id, entity);
    }

    // Pin MySQL to the id-leading indexes (same rationale as EntityDAO.deleteByIds): when stats
    // are stale or an IN-list covers a large share of the table, MySQL falls back to a full scan
    // on PRIMARY or idx_er_fromEntity_toEntity and locks unrelated entities' rows, causing AB/BA
    // deadlocks during concurrent bulk hard deletes. PostgreSQL treats /*+ ... */ as a comment.
    @SqlUpdate(
        "DELETE /*+ INDEX(entity_relationship PRIMARY) */ FROM entity_relationship "
            + "WHERE fromId = :id AND fromEntity = :entity")
    void deleteAllFrom(@BindUUID("id") UUID id, @Bind("entity") String entity);

    @SqlUpdate(
        "DELETE /*+ INDEX(entity_relationship to_entity_type_index) */ FROM entity_relationship "
            + "WHERE toId = :id AND toEntity = :entity")
    void deleteAllTo(@BindUUID("id") UUID id, @Bind("entity") String entity);

    // Batch deletion methods for improved performance
    @Transaction
    default void batchDeleteRelationships(List<UUID> entityIds, String entityType) {
      if (entityIds == null || entityIds.isEmpty()) {
        return;
      }

      // Process in chunks of 500 to avoid hitting database query limits
      int batchSize = 500;
      for (int i = 0; i < entityIds.size(); i += batchSize) {
        int endIndex = Math.min(i + batchSize, entityIds.size());
        List<String> batch =
            entityIds.subList(i, endIndex).stream()
                .map(UUID::toString)
                .collect(Collectors.toList());

        batchDeleteFrom(batch, entityType);
        batchDeleteTo(batch, entityType);
      }
    }

    @SqlUpdate(
        "DELETE /*+ INDEX(entity_relationship PRIMARY) */ FROM entity_relationship "
            + "WHERE fromId IN (<ids>) AND fromEntity = :entityType")
    void batchDeleteFrom(@BindList("ids") List<String> ids, @Bind("entityType") String entityType);

    @SqlUpdate(
        "DELETE /*+ INDEX(entity_relationship to_entity_type_index) */ FROM entity_relationship "
            + "WHERE toId IN (<ids>) AND toEntity = :entityType")
    void batchDeleteTo(@BindList("ids") List<String> ids, @Bind("entityType") String entityType);

    @SqlUpdate(
        "DELETE FROM entity_relationship "
            + "WHERE (toId IN (<ids>) AND toEntity = :entity) "
            + "   OR (fromId IN (<ids>) AND fromEntity = :entity)")
    void deleteAllByThreadIds(@BindList("ids") List<String> ids, @Bind("entity") String entity);

    @SqlUpdate("DELETE from entity_relationship WHERE fromId = :id or toId = :id")
    void deleteAllWithId(@BindUUID("id") UUID id);

    @ConnectionAwareSqlUpdate(
        value =
            "DELETE FROM entity_relationship "
                + "WHERE JSON_UNQUOTE(JSON_EXTRACT(json, '$.source')) = :source AND toId = :toId AND toEntity = :toEntity "
                + "AND relation = :relation",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "DELETE FROM entity_relationship "
                + "WHERE  json->>'source' = :source AND (toId = :toId AND toEntity = :toEntity) "
                + "AND relation = :relation",
        connectionType = POSTGRES)
    void deleteLineageBySource(
        @BindUUID("toId") UUID toId,
        @Bind("toEntity") String toEntity,
        @Bind("source") String source,
        @Bind("relation") int relation);

    @ConnectionAwareSqlUpdate(
        value =
            "DELETE FROM entity_relationship "
                + "WHERE (json->>'$.pipeline.id' = :toId "
                + "OR toId = :toId) AND relation = :relation "
                + "AND JSON_UNQUOTE(JSON_EXTRACT(json, '$.source')) = :source",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "DELETE FROM entity_relationship "
                + "WHERE (json->'pipeline'->>'id' =:toId OR toId = :toId) AND relation = :relation "
                + "AND json->>'source' = :source",
        connectionType = POSTGRES)
    void deleteLineageBySourcePipeline(
        @BindUUID("toId") UUID toId, @Bind("source") String source, @Bind("relation") int relation);

    class FromRelationshipMapper implements RowMapper<EntityRelationshipRecord> {
      @Override
      public EntityRelationshipRecord map(ResultSet rs, StatementContext ctx) throws SQLException {
        return EntityRelationshipRecord.builder()
            .id(UUID.fromString(rs.getString("fromId")))
            .type(rs.getString("fromEntity"))
            .json(rs.getString("json"))
            .build();
      }
    }

    class ToRelationshipMapper implements RowMapper<EntityRelationshipRecord> {
      @Override
      public EntityRelationshipRecord map(ResultSet rs, StatementContext ctx) throws SQLException {
        return EntityRelationshipRecord.builder()
            .id(UUID.fromString(rs.getString("toId")))
            .type(rs.getString("toEntity"))
            .json(rs.getString("json"))
            .build();
      }
    }

    class ToRelationshipCountMapper implements RowMapper<EntityRelationshipCount> {
      @Override
      public EntityRelationshipCount map(ResultSet rs, StatementContext ctx) throws SQLException {
        return EntityRelationshipCount.builder()
            .id(UUID.fromString(rs.getString(1)))
            .count(rs.getInt(2))
            .build();
      }
    }

    class RelationTypeUsageCountMapper implements RowMapper<RelationshipTypeUsage> {
      @Override
      public RelationshipTypeUsage map(ResultSet rs, StatementContext ctx) throws SQLException {
        String relationshipTypeName = rs.getString("relationshipTypeName");
        String relationshipTypeId = rs.getString("relationshipTypeId");
        EntityReference relationshipType =
            new EntityReference()
                .withId(
                    relationshipTypeId == null
                        ? RelationshipTypeIds.stableId(relationshipTypeName)
                        : UUID.fromString(relationshipTypeId))
                .withType(Entity.RELATIONSHIP_TYPE)
                .withName(relationshipTypeName);
        return new RelationshipTypeUsage()
            .withRelationshipType(relationshipType)
            .withCount(rs.getInt("cnt"));
      }
    }

    class MemoryAnchorEdgeMapper implements RowMapper<MemoryAnchorEdge> {
      @Override
      public MemoryAnchorEdge map(ResultSet rs, StatementContext ctx) throws SQLException {
        return new MemoryAnchorEdge(
            UUID.fromString(rs.getString("fromId")),
            rs.getString("fromEntity"),
            rs.getInt("relation"));
      }
    }

    class RelationshipObjectMapper implements RowMapper<EntityRelationshipObject> {
      @Override
      public EntityRelationshipObject map(ResultSet rs, StatementContext ctx) throws SQLException {
        return EntityRelationshipObject.builder()
            .fromId(rs.getString("fromId"))
            .fromEntity(rs.getString("fromEntity"))
            .toEntity(rs.getString("toEntity"))
            .toId(rs.getString("toId"))
            .relation(rs.getInt("relation"))
            .json(rs.getString("json"))
            .jsonSchema(rs.getString("jsonSchema"))
            .build();
      }
    }

    // Like RelationshipObjectMapper but also projects relationType, needed by the keyset scan so
    // its
    // cursor can advance over the full primary key. Kept separate because the 27 other queries
    // using
    // RelationshipObjectMapper do not select relationType.
    class RelationshipWithTypeObjectMapper implements RowMapper<EntityRelationshipObject> {
      @Override
      public EntityRelationshipObject map(ResultSet rs, StatementContext ctx) throws SQLException {
        return EntityRelationshipObject.builder()
            .fromId(rs.getString("fromId"))
            .fromEntity(rs.getString("fromEntity"))
            .toEntity(rs.getString("toEntity"))
            .toId(rs.getString("toId"))
            .relation(rs.getInt("relation"))
            .relationType(rs.getString("relationType"))
            .json(rs.getString("json"))
            .jsonSchema(rs.getString("jsonSchema"))
            .build();
      }
    }
  }

  interface FieldRelationshipDAO {
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT IGNORE INTO field_relationship(fromFQNHash, toFQNHash, fromFQN, toFQN, fromType, toType, relation, json) "
                + "VALUES (:fromFQNHash, :toFQNHash, :fromFQN, :toFQN, :fromType, :toType, :relation, :json)",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO field_relationship(fromFQNHash, toFQNHash, fromFQN, toFQN, fromType, toType, relation, json) "
                + "VALUES (:fromFQNHash, :toFQNHash, :fromFQN, :toFQN, :fromType, :toType, :relation, (:json :: jsonb)) "
                + "ON CONFLICT (fromFQNHash, toFQNHash, relation) DO NOTHING",
        connectionType = POSTGRES)
    void insert(
        @BindFQN("fromFQNHash") String fromFQNHash,
        @BindFQN("toFQNHash") String toFQNHash,
        @Bind("fromFQN") String fromFQN,
        @Bind("toFQN") String toFQN,
        @Bind("fromType") String fromType,
        @Bind("toType") String toType,
        @Bind("relation") int relation,
        @BindJson("json") String json);

    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO field_relationship(fromFQNHash, toFQNHash, fromFQN, toFQN, fromType, toType, relation, jsonSchema, json) "
                + "VALUES (:fromFQNHash, :toFQNHash, :fromFQN, :toFQN, :fromType, :toType, :relation, :jsonSchema, :json) "
                + "ON DUPLICATE KEY UPDATE json = :json",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO field_relationship(fromFQNHash, toFQNHash, fromFQN, toFQN, fromType, toType, relation, jsonSchema, json) "
                + "VALUES (:fromFQNHash, :toFQNHash, :fromFQN, :toFQN, :fromType, :toType, :relation, :jsonSchema, (:json :: jsonb)) "
                + "ON CONFLICT (fromFQNHash, toFQNHash, relation) DO UPDATE SET json = EXCLUDED.json",
        connectionType = POSTGRES)
    void upsert(
        @BindFQN("fromFQNHash") String fromFQNHash,
        @BindFQN("toFQNHash") String toFQNHash,
        @Bind("fromFQN") String fromFQN,
        @Bind("toFQN") String toFQN,
        @Bind("fromType") String fromType,
        @Bind("toType") String toType,
        @Bind("relation") int relation,
        @Bind("jsonSchema") String jsonSchema,
        @BindJson("json") String json);

    @SqlQuery(
        "SELECT json FROM field_relationship WHERE "
            + "fromFQNHash = :fromFQNHash AND toFQNHash = :toFQNHash AND fromType = :fromType "
            + "AND toType = :toType AND relation = :relation")
    String find(
        @BindFQN("fromFQNHash") String fromFQNHash,
        @BindFQN("toFQNHash") String toFQNHash,
        @Bind("fromType") String fromType,
        @Bind("toType") String toType,
        @Bind("relation") int relation);

    @SqlQuery(
        "SELECT fromFQN, fromType, json FROM field_relationship WHERE "
            + "toFQNHash = :toFQNHash AND toType = :toType AND relation = :relation")
    @RegisterRowMapper(FromFieldMapper.class)
    List<Triple<String, String, String>> findFrom(
        @BindFQN("toFQNHash") String toFQNHash,
        @Bind("toType") String toType,
        @Bind("relation") int relation);

    @SqlQuery(
        "SELECT fromFQN, toFQN, json FROM field_relationship WHERE "
            + "fromFQNHash LIKE :concatFqnPrefixHash AND fromType = :fromType AND toType = :toType "
            + "AND relation = :relation")
    @RegisterRowMapper(ToFieldMapper.class)
    List<Triple<String, String, String>> listToByPrefix(
        @BindConcat(
                value = "concatFqnPrefixHash",
                parts = {":fqnPrefixHash", "%"},
                hash = true)
            String fqnPrefixHash,
        @Bind("fromType") String fromType,
        @Bind("toType") String toType,
        @Bind("relation") int relation);

    @Deprecated(since = "Release 1.1")
    @SqlQuery(
        "SELECT DISTINCT fromFQN, toFQN FROM field_relationship WHERE fromFQNHash = '' or fromFQNHash is null or toFQNHash = '' or toFQNHash is null LIMIT :limit")
    @RegisterRowMapper(FieldRelationShipMapper.class)
    List<Pair<String, String>> migrationListDistinctWithOffset(@Bind("limit") int limit);

    @SqlQuery(
        "SELECT fromFQN, toFQN, json FROM field_relationship WHERE "
            + "fromFQNHash = :fqnHash AND fromType = :type AND toType = :otherType AND relation = :relation "
            + "UNION "
            + "SELECT toFQN, fromFQN, json FROM field_relationship WHERE "
            + "toFQNHash = :fqnHash AND toType = :type AND fromType = :otherType AND relation = :relation")
    @RegisterRowMapper(ToFieldMapper.class)
    List<Triple<String, String, String>> listBidirectional(
        @BindFQN("fqnHash") String fqnHash,
        @Bind("type") String type,
        @Bind("otherType") String otherType,
        @Bind("relation") int relation);

    @SqlQuery(
        "SELECT fromFQN, toFQN, json FROM field_relationship WHERE "
            + "fromFQNHash LIKE :concatFqnPrefixHash AND fromType = :type AND toType = :otherType AND relation = :relation "
            + "UNION "
            + "SELECT toFQN, fromFQN, json FROM field_relationship WHERE "
            + "toFQNHash LIKE :concatFqnPrefixHash AND toType = :type AND fromType = :otherType AND relation = :relation")
    @RegisterRowMapper(ToFieldMapper.class)
    List<Triple<String, String, String>> listBidirectionalByPrefix(
        @BindConcat(
                value = "concatFqnPrefixHash",
                parts = {":fqnPrefixHash", "%"},
                hash = true)
            String fqnPrefixHash,
        @Bind("type") String type,
        @Bind("otherType") String otherType,
        @Bind("relation") int relation);

    /**
     * Deletes the rows under {@code fqn}, an FQN of {@code entityType}. Custom property definitions
     * are rows of type {@code type} under an entity type's name, so only deleting that type removes
     * them; an entity of another type that shares the name leaves them alone.
     */
    default void deleteAllByPrefix(String fqn, String entityType) {
      Map<String, String> bindMap = prefixBindings(fqn);
      String condition =
          "WHERE (toFQNHash LIKE :prefix OR fromFQNHash LIKE :prefix)" + typeCondition(entityType);
      deleteAllByPrefixInternal(condition, bindMap);
    }

    /**
     * {@link #deleteAllByPrefix} except the rows at and under the kept subtrees, which belong to
     * entities a hard delete leaves in place.
     */
    default void deleteAllByPrefixOutside(
        String fqn, String entityType, List<String> keptSubtreeHashes) {
      Map<String, String> bindMap = prefixBindings(fqn);
      String toOutside =
          FqnKeyedRowCleanup.outsideKeptSubtrees("toFQNHash", keptSubtreeHashes, bindMap);
      String fromOutside =
          FqnKeyedRowCleanup.outsideKeptSubtrees("fromFQNHash", keptSubtreeHashes, bindMap);
      String condition =
          "WHERE ((toFQNHash LIKE :prefix"
              + toOutside
              + ") OR (fromFQNHash LIKE :prefix"
              + fromOutside
              + "))"
              + typeCondition(entityType);
      deleteAllByPrefixInternal(condition, bindMap);
    }

    private static Map<String, String> prefixBindings(String fqn) {
      Map<String, String> bindMap = new HashMap<>();
      bindMap.put(
          "prefix", String.format("%s%s%%", FullyQualifiedName.buildHash(fqn), Entity.SEPARATOR));
      bindMap.put("typeRow", Entity.TYPE);
      return bindMap;
    }

    private static String typeCondition(String entityType) {
      return Entity.TYPE.equals(entityType)
          ? " AND fromType = :typeRow AND toType = :typeRow"
          : " AND fromType <> :typeRow AND toType <> :typeRow";
    }

    @SqlUpdate("DELETE from field_relationship <cond>")
    void deleteAllByPrefixInternal(
        @Define("cond") String cond, @BindMap Map<String, String> bindings);

    @SqlUpdate(
        "DELETE from field_relationship WHERE fromFQNHash = :fromFQNHash AND toFQNHash = :toFQNHash AND fromType = :fromType "
            + "AND toType = :toType AND relation = :relation")
    void delete(
        @BindFQN("fromFQNHash") String fromFQNHash,
        @BindFQN("toFQNHash") String toFQNHash,
        @Bind("fromType") String fromType,
        @Bind("toType") String toType,
        @Bind("relation") int relation);

    default void renameByToFQN(String oldToFQN, String newToFQN) {
      renameByToFQNInternal(
          oldToFQN,
          FullyQualifiedName.buildHash(oldToFQN),
          newToFQN,
          FullyQualifiedName.buildHash(newToFQN)); // First rename targetFQN from oldFQN to newFQN
      renameByToFQNPrefix(oldToFQN, newToFQN);
      // Rename all the targetFQN prefixes starting with the oldFQN to newFQN
    }

    @SqlUpdate(
        "Update field_relationship set toFQN  = :newToFQN , toFQNHash  = :newToFQNHash "
            + "where fromtype = 'THREAD' AND relation='3' AND toFQN = :oldToFQN and toFQNHash =:oldToFQNHash ;")
    void renameByToFQNInternal(
        @Bind("oldToFQN") String oldToFQN,
        @Bind("oldToFQNHash") String oldToFQNHash,
        @Bind("newToFQN") String newToFQN,
        @Bind("newToFQNHash") String newToFQNHash);

    default void renameByToFQNPrefix(String oldToFQNPrefix, String newToFQNPrefix) {
      String oldHash = FullyQualifiedName.buildHash(oldToFQNPrefix);
      String newHash = FullyQualifiedName.buildHash(newToFQNPrefix);
      renameByToFQNPrefixInternal(
          oldToFQNPrefix + Entity.SEPARATOR,
          newToFQNPrefix + Entity.SEPARATOR,
          oldHash + Entity.SEPARATOR,
          newHash + Entity.SEPARATOR,
          escapeLikeBindValue(oldToFQNPrefix) + Entity.SEPARATOR + "%",
          oldHash + Entity.SEPARATOR + "%");
    }

    @SqlUpdate(
        "UPDATE field_relationship SET toFQN = REPLACE(toFQN, :oldPrefix, :newPrefix), "
            + "toFQNHash = REPLACE(toFQNHash, :oldHashPrefix, :newHashPrefix) "
            + "WHERE fromtype = 'THREAD' AND relation = '3' "
            + "AND toFQN LIKE :oldPrefixLike AND toFQNHash LIKE :oldHashLike")
    void renameByToFQNPrefixInternal(
        @Bind("oldPrefix") String oldPrefix,
        @Bind("newPrefix") String newPrefix,
        @Bind("oldHashPrefix") String oldHashPrefix,
        @Bind("newHashPrefix") String newHashPrefix,
        @Bind("oldPrefixLike") String oldPrefixLike,
        @Bind("oldHashLike") String oldHashLike);

    class FromFieldMapper implements RowMapper<Triple<String, String, String>> {
      @Override
      public Triple<String, String, String> map(ResultSet rs, StatementContext ctx)
          throws SQLException {
        return Triple.of(rs.getString("fromFQN"), rs.getString("fromType"), rs.getString("json"));
      }
    }

    class ToFieldMapper implements RowMapper<Triple<String, String, String>> {
      @Override
      public Triple<String, String, String> map(ResultSet rs, StatementContext ctx)
          throws SQLException {
        return Triple.of(rs.getString("fromFQN"), rs.getString("toFQN"), rs.getString("json"));
      }
    }

    class FieldRelationShipMapper implements RowMapper<Pair<String, String>> {
      @Override
      public Pair<String, String> map(ResultSet rs, StatementContext ctx) throws SQLException {
        return Pair.of(rs.getString("fromFQN"), rs.getString("toFQN"));
      }
    }

    @Getter
    @Setter
    class FieldRelationship {
      private String fromFQNHash;
      private String toFQNHash;
      private String fromFQN;
      private String toFQN;
      private String fromType;
      private String toType;
      private int relation;
      private String jsonSchema;
      private String json;
    }

    // Batch counterpart of insert(...) for INSERT-only callers that loop one round trip per row.
    // Binds the FieldRelationship bean's pre-hashed fromFQNHash/toFQNHash directly (callers must
    // hash via FullyQualifiedName.buildHash, mirroring @BindFQN on the single-row insert), and
    // omits the nullable json column so the per-row Postgres ::jsonb cast is unnecessary.
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT IGNORE INTO field_relationship(fromFQNHash, toFQNHash, fromFQN, toFQN, fromType, toType, relation) "
                + "VALUES <values>",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO field_relationship(fromFQNHash, toFQNHash, fromFQN, toFQN, fromType, toType, relation) "
                + "VALUES <values> ON CONFLICT (fromFQNHash, toFQNHash, relation) DO NOTHING",
        connectionType = POSTGRES)
    void insertMany(
        @BindBeanList(
                value = "values",
                propertyNames = {
                  "fromFQNHash",
                  "toFQNHash",
                  "fromFQN",
                  "toFQN",
                  "fromType",
                  "toType",
                  "relation"
                })
            List<FieldRelationship> values);
  }

  /**
   * Rows every domain lineage rollup writer locks before it reads or writes one, so writers of a
   * domain pair serialize even before its rollup row exists. Inside a transaction the lock is held
   * until it ends. Null means the row is missing.
   * ADR:2026-11-26-domain-lineage-rollup-writers-lock-guard-rows-in-one-order
   */
  interface DomainLineageGuardDAO {
    @SqlQuery("SELECT id FROM domain_lineage_guard WHERE id = :id FOR UPDATE")
    String lockExclusive(@Bind("id") String id);

    @SqlQuery("SELECT id FROM domain_lineage_guard WHERE id = :id FOR SHARE")
    String lockShared(@Bind("id") String id);
  }

  /**
   * The guard rows workflow steps lock first, one per entity, each locked until its transaction
   * ends. ADR:2026-12-21-workflow-steps-lock-a-guard-row-per-entity-first
   */
  interface WorkflowSubjectGuardDAO {
    /**
     * Adds the entity's row unless it exists. MySQL locks the row exclusively either way; locking
     * it shared first, as {@code INSERT IGNORE} does, deadlocks two steps upgrading at once.
     */
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO workflow_subject_guard (entityId) VALUES (:entityId) "
                + "ON DUPLICATE KEY UPDATE entityId = entityId",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO workflow_subject_guard (entityId) VALUES (:entityId) "
                + "ON CONFLICT (entityId) DO NOTHING",
        connectionType = POSTGRES)
    void insertIfAbsent(@Bind("entityId") String entityId);

    /**
     * Locks the entity's row and returns its id, or null when there is none. One entity per
     * statement: for a list MySQL may scan the whole table, and then waits on the rows of entities
     * that are not in it.
     */
    @SqlQuery("SELECT entityId FROM workflow_subject_guard WHERE entityId = :entityId FOR UPDATE")
    String lockIfPresent(@Bind("entityId") String entityId);
  }

  /** The single row recording which domain lineage repairs are due. */
  interface DomainLineageRebuildStateDAO {
    @SqlQuery(
        "SELECT driftVersion, rebuiltVersion, reindexedVersion, firstDriftedAt, lastDriftedAt, "
            + "lastRebuiltAt, lastReindexedAt, lastReason FROM domain_lineage_rebuild_state "
            + "WHERE id = 'active'")
    @RegisterRowMapper(DomainLineageRebuildStateMapper.class)
    DomainLineageRecovery.State read();

    /** Counts one domain write whose descendants were left for the rebuild. */
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO domain_lineage_rebuild_state "
                + "(id, driftVersion, firstDriftedAt, lastDriftedAt, lastReason) "
                + "VALUES ('active', 1, :now, :now, :reason) ON DUPLICATE KEY UPDATE "
                + "firstDriftedAt = IF(driftVersion <= rebuiltVersion "
                + "AND driftVersion <= reindexedVersion, VALUES(firstDriftedAt), firstDriftedAt), "
                + "driftVersion = driftVersion + 1, lastDriftedAt = VALUES(lastDriftedAt), "
                + "lastReason = VALUES(lastReason)",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO domain_lineage_rebuild_state AS s "
                + "(id, driftVersion, firstDriftedAt, lastDriftedAt, lastReason) "
                + "VALUES ('active', 1, :now, :now, :reason) ON CONFLICT (id) DO UPDATE SET "
                + "firstDriftedAt = CASE WHEN s.driftVersion <= s.rebuiltVersion "
                + "AND s.driftVersion <= s.reindexedVersion THEN EXCLUDED.firstDriftedAt "
                + "ELSE s.firstDriftedAt END, driftVersion = s.driftVersion + 1, "
                + "lastDriftedAt = EXCLUDED.lastDriftedAt, lastReason = EXCLUDED.lastReason",
        connectionType = POSTGRES)
    void recordDrift(@Bind("now") long now, @Bind("reason") String reason);

    @SqlUpdate(
        "UPDATE domain_lineage_rebuild_state SET "
            + "rebuiltVersion = GREATEST(rebuiltVersion, :version), lastRebuiltAt = :now "
            + "WHERE id = 'active'")
    int markRebuilt(@Bind("version") long version, @Bind("now") long now);

    @SqlUpdate(
        "UPDATE domain_lineage_rebuild_state SET "
            + "reindexedVersion = GREATEST(reindexedVersion, :version), lastReindexedAt = :now "
            + "WHERE id = 'active'")
    int markReindexed(@Bind("version") long version, @Bind("now") long now);

    class DomainLineageRebuildStateMapper implements RowMapper<DomainLineageRecovery.State> {
      @Override
      public DomainLineageRecovery.State map(final ResultSet rs, final StatementContext ctx)
          throws SQLException {
        return new DomainLineageRecovery.State(
            rs.getLong("driftVersion"),
            rs.getLong("rebuiltVersion"),
            rs.getLong("reindexedVersion"),
            rs.getLong("firstDriftedAt"),
            rs.getLong("lastDriftedAt"),
            rs.getLong("lastRebuiltAt"),
            rs.getLong("lastReindexedAt"),
            rs.getString("lastReason"));
      }
    }
  }
}
