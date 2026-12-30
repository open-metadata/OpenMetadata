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

import static org.openmetadata.service.jdbi3.locator.ConnectionType.MYSQL;
import static org.openmetadata.service.jdbi3.locator.ConnectionType.POSTGRES;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jdbi.v3.core.mapper.RowMapper;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.sqlobject.CreateSqlObject;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.customizer.BindMap;
import org.jdbi.v3.sqlobject.customizer.BindMethods;
import org.jdbi.v3.sqlobject.customizer.Define;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import org.openmetadata.schema.dataInsight.kpi.Kpi;
import org.openmetadata.schema.entities.docStore.Document;
import org.openmetadata.schema.entity.automations.Workflow;
import org.openmetadata.schema.entity.context.ContextMemory;
import org.openmetadata.schema.entity.data.APICollection;
import org.openmetadata.schema.entity.data.APIEndpoint;
import org.openmetadata.schema.entity.data.DashboardDataModel;
import org.openmetadata.schema.entity.learning.LearningResource;
import org.openmetadata.schema.governance.workflows.WorkflowDefinition;
import org.openmetadata.service.docstore.PrivateDocumentType;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlQuery;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlUpdate;
import org.openmetadata.service.util.FullyQualifiedName;
import org.openmetadata.service.util.jdbi.BindFQN;
import org.openmetadata.service.util.jdbi.BindJson;
import org.openmetadata.service.util.jdbi.BindUUID;

public interface WorkflowDocStoreDAOs {
  @CreateSqlObject
  KpiDAO kpiDAO();

  @CreateSqlObject
  WorkflowDAO workflowDAO();

  @CreateSqlObject
  DataModelDAO dashboardDataModelDAO();

  @CreateSqlObject
  DocStoreDAO docStoreDAO();

  @CreateSqlObject
  LearningResourceDAO learningResourceDAO();

  @CreateSqlObject
  ContextMemoryDAO contextMemoryDAO();

  @CreateSqlObject
  SuggestionDAO suggestionDAO();

  @CreateSqlObject
  APICollectionDAO apiCollectionDAO();

  @CreateSqlObject
  APIEndpointDAO apiEndpointDAO();

  @CreateSqlObject
  WorkflowDefinitionDAO workflowDefinitionDAO();

  @CreateSqlObject
  WorkflowInstanceTimeSeriesDAO workflowInstanceTimeSeriesDAO();

  @CreateSqlObject
  WorkflowInstanceStateTimeSeriesDAO workflowInstanceStateTimeSeriesDAO();

  @CreateSqlObject
  RecognizerFeedbackDAO recognizerFeedbackDAO();

  interface KpiDAO extends EntityDAO<Kpi> {
    @Override
    default String getTableName() {
      return "kpi_entity";
    }

    @Override
    default Class<Kpi> getEntityClass() {
      return Kpi.class;
    }
  }

  interface WorkflowDAO extends EntityDAO<Workflow> {
    @Override
    default String getTableName() {
      return "automations_workflow";
    }

    @Override
    default Class<Workflow> getEntityClass() {
      return Workflow.class;
    }

    @Override
    default List<String> listBefore(
        ListFilter filter, int limit, String beforeName, String beforeId) {
      String workflowType = filter.getQueryParam("workflowType");
      String workflowStatus = filter.getQueryParam("workflowStatus");
      String condition = filter.getConditionForEntity(getTableName());

      if (workflowType == null && workflowStatus == null) {
        return EntityDAO.super.listBefore(filter, limit, beforeName, beforeId);
      }

      StringBuilder sqlCondition = new StringBuilder();
      sqlCondition.append(String.format("%s ", condition));

      if (workflowType != null) {
        sqlCondition.append("AND workflowType=:workflowType ");
      }

      if (workflowStatus != null) {
        sqlCondition.append("AND status=:workflowStatus ");
      }

      return listBefore(
          getTableName(),
          filter.getQueryParams(),
          sqlCondition.toString(),
          limit,
          beforeName,
          beforeId);
    }

    @Override
    default List<String> listAfter(ListFilter filter, int limit, String afterName, String afterId) {
      String workflowType = filter.getQueryParam("workflowType");
      String workflowStatus = filter.getQueryParam("workflowStatus");
      String condition = filter.getConditionForEntity(getTableName());

      if (workflowType == null && workflowStatus == null) {
        return EntityDAO.super.listAfter(filter, limit, afterName, afterId);
      }

      StringBuilder sqlCondition = new StringBuilder();
      sqlCondition.append(String.format("%s ", condition));

      if (workflowType != null) {
        sqlCondition.append("AND workflowType=:workflowType ");
      }

      if (workflowStatus != null) {
        sqlCondition.append("AND status=:workflowStatus ");
      }

      return listAfter(
          getTableName(),
          filter.getQueryParams(),
          sqlCondition.toString(),
          limit,
          afterName,
          afterId);
    }

    @Override
    default int listCount(ListFilter filter) {
      String workflowType = filter.getQueryParam("workflowType");
      String workflowStatus = filter.getQueryParam("workflowStatus");
      String condition = filter.getConditionForEntity(getTableName());

      if (workflowType == null && workflowStatus == null) {
        return EntityDAO.super.listCount(filter);
      }

      StringBuilder sqlCondition = new StringBuilder();
      sqlCondition.append(String.format("%s ", condition));

      if (workflowType != null) {
        sqlCondition.append("AND workflowType=:workflowType ");
      }

      if (workflowStatus != null) {
        sqlCondition.append("AND status=:workflowStatus ");
      }

      return listCount(getTableName(), filter.getQueryParams(), sqlCondition.toString());
    }

    @SqlQuery(
        value =
            "SELECT json FROM ("
                + "SELECT name, id, json FROM <table> <sqlCondition> AND "
                + "(<table>.name < :beforeName OR (<table>.name = :beforeName AND <table>.id < :beforeId))  "
                + "ORDER BY name DESC,id DESC "
                + "LIMIT :limit"
                + ") last_rows_subquery ORDER BY name,id")
    List<String> listBefore(
        @Define("table") String table,
        @BindMap Map<String, ?> params,
        @Define("sqlCondition") String sqlCondition,
        @Bind("limit") int limit,
        @Bind("beforeName") String beforeName,
        @Bind("beforeId") String beforeId);

    @SqlQuery(
        value =
            "SELECT json FROM <table> <sqlCondition> AND (<table>.name > :afterName OR (<table>.name = :afterName AND <table>.id > :afterId))  ORDER BY name,id LIMIT :limit")
    List<String> listAfter(
        @Define("table") String table,
        @BindMap Map<String, ?> params,
        @Define("sqlCondition") String sqlCondition,
        @Bind("limit") int limit,
        @Bind("afterName") String afterName,
        @Bind("afterId") String afterId);

    @SqlQuery(value = "SELECT count(*) FROM <table> <sqlCondition>")
    int listCount(
        @Define("table") String table,
        @BindMap Map<String, ?> params,
        @Define("sqlCondition") String sqlCondition);

    /**
     * Ids of workflows untouched since {@code cutoffTs}, oldest first, for the DataRetention app.
     * Every workflow type here is a record of one finished run rather than configuration, so age
     * alone decides: a run still in flight has a recent {@code updatedAt}.
     */
    @SqlQuery(
        "SELECT id FROM automations_workflow WHERE updatedAt < :cutoffTs "
            + "ORDER BY updatedAt LIMIT :limit")
    List<String> listIdsBeforeCutoff(@Bind("cutoffTs") long cutoffTs, @Bind("limit") int limit);
  }

  interface DataModelDAO extends EntityDAO<DashboardDataModel> {
    @Override
    default String getTableName() {
      return "dashboard_data_model_entity";
    }

    @Override
    default Class<DashboardDataModel> getEntityClass() {
      return DashboardDataModel.class;
    }

    @Override
    default String getNameHashColumn() {
      return "fqnHash";
    }
  }

  interface DocStoreDAO extends EntityDAO<Document> {
    @Override
    default String getTableName() {
      return "doc_store";
    }

    @Override
    default Class<Document> getEntityClass() {
      return Document.class;
    }

    @Override
    default String getNameHashColumn() {
      return "fqnHash";
    }

    @Override
    default boolean supportsSoftDelete() {
      return false;
    }

    @Override
    default List<String> listBefore(
        ListFilter filter, int limit, String beforeName, String beforeId) {
      String entityType = filter.getQueryParam("entityType");
      String fqnPrefix = filter.getQueryParam("fqnPrefix");
      String excludedEntityType =
          filter.getQueryParam(PrivateDocumentType.EXCLUDED_ENTITY_TYPE_FILTER);
      String cond = filter.getConditionForEntity(getTableName());
      if (entityType == null && fqnPrefix == null && excludedEntityType == null) {
        return EntityDAO.super.listBefore(filter, limit, beforeName, beforeId);
      }

      StringBuilder mysqlCondition = new StringBuilder();
      StringBuilder psqlCondition = new StringBuilder();
      mysqlCondition.append(cond);
      psqlCondition.append(cond);

      if (fqnPrefix != null) {
        String fqnPrefixHash = FullyQualifiedName.buildHash(fqnPrefix);
        filter.queryParams.put("fqnPrefixHash", fqnPrefixHash);
        filter.queryParams.put("concatFqnPrefixHash", fqnPrefixHash + ".%");
        String fqnCond = " AND (fqnHash LIKE :concatFqnPrefixHash OR fqnHash=:fqnPrefixHash)";
        mysqlCondition.append(fqnCond);
        psqlCondition.append(fqnCond);
      }

      if (entityType != null) {
        mysqlCondition.append(" AND entityType=:entityType ");
        psqlCondition.append(" AND entityType=:entityType ");
      }
      appendExcludedEntityType(mysqlCondition, psqlCondition, excludedEntityType);

      return listBefore(
          getTableName(),
          filter.getQueryParams(),
          mysqlCondition.toString(),
          psqlCondition.toString(),
          limit,
          beforeName,
          beforeId);
    }

    @Override
    default List<String> listAfter(ListFilter filter, int limit, String afterName, String afterId) {
      String entityType = filter.getQueryParam("entityType");
      String fqnPrefix = filter.getQueryParam("fqnPrefix");
      String excludedEntityType =
          filter.getQueryParam(PrivateDocumentType.EXCLUDED_ENTITY_TYPE_FILTER);
      String cond = filter.getConditionForEntity(getTableName());

      if (entityType == null && fqnPrefix == null && excludedEntityType == null) {
        return EntityDAO.super.listAfter(filter, limit, afterName, afterId);
      }

      StringBuilder mysqlCondition = new StringBuilder();
      StringBuilder psqlCondition = new StringBuilder();
      mysqlCondition.append(cond);
      psqlCondition.append(cond);

      if (fqnPrefix != null) {
        String fqnPrefixHash = FullyQualifiedName.buildHash(fqnPrefix);
        filter.queryParams.put("fqnPrefixHash", fqnPrefixHash);
        filter.queryParams.put("concatFqnPrefixHash", fqnPrefixHash + ".%");
        String fqnCond = " AND (fqnHash LIKE :concatFqnPrefixHash OR fqnHash=:fqnPrefixHash)";
        mysqlCondition.append(fqnCond);
        psqlCondition.append(fqnCond);
      }
      if (entityType != null) {
        mysqlCondition.append(" AND entityType=:entityType ");
        psqlCondition.append(" AND entityType=:entityType ");
      }
      appendExcludedEntityType(mysqlCondition, psqlCondition, excludedEntityType);

      return listAfter(
          getTableName(),
          filter.getQueryParams(),
          mysqlCondition.toString(),
          psqlCondition.toString(),
          limit,
          afterName,
          afterId);
    }

    @Override
    default int listCount(ListFilter filter) {
      String entityType = filter.getQueryParam("entityType");
      String fqnPrefix = filter.getQueryParam("fqnPrefix");
      String excludedEntityType =
          filter.getQueryParam(PrivateDocumentType.EXCLUDED_ENTITY_TYPE_FILTER);
      String cond = filter.getConditionForEntity(getTableName());

      if (entityType == null && fqnPrefix == null && excludedEntityType == null) {
        return EntityDAO.super.listCount(filter);
      }

      StringBuilder mysqlCondition = new StringBuilder();
      StringBuilder psqlCondition = new StringBuilder();
      mysqlCondition.append(cond);
      psqlCondition.append(cond);

      if (fqnPrefix != null) {
        String fqnPrefixHash = FullyQualifiedName.buildHash(fqnPrefix);
        filter.queryParams.put("fqnPrefixHash", fqnPrefixHash);
        filter.queryParams.put("concatFqnPrefixHash", fqnPrefixHash + ".%");
        String fqnCond = " AND (fqnHash LIKE :concatFqnPrefixHash OR fqnHash=:fqnPrefixHash)";
        mysqlCondition.append(fqnCond);
        psqlCondition.append(fqnCond);
      }

      if (entityType != null) {
        mysqlCondition.append(" AND entityType=:entityType ");
        psqlCondition.append(" AND entityType=:entityType ");
      }
      appendExcludedEntityType(mysqlCondition, psqlCondition, excludedEntityType);

      return listCount(
          getTableName(),
          getNameHashColumn(),
          filter.getQueryParams(),
          mysqlCondition.toString(),
          psqlCondition.toString());
    }

    private static void appendExcludedEntityType(
        StringBuilder mysqlCondition, StringBuilder psqlCondition, String excludedEntityType) {
      if (excludedEntityType != null) {
        mysqlCondition.append(" AND entityType<>:excludedEntityType ");
        psqlCondition.append(" AND entityType<>:excludedEntityType ");
      }
    }

    @ConnectionAwareSqlQuery(
        value =
            "SELECT json FROM ("
                + "SELECT name, id, json FROM <table> <mysqlCond> AND "
                + "(name < :beforeName OR (name = :beforeName AND id < :beforeId))  "
                + "ORDER BY name DESC,id DESC "
                + "LIMIT :limit"
                + ") last_rows_subquery ORDER BY name,id",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT json FROM ("
                + "SELECT name, id, json FROM <table> <psqlCond> AND "
                + "(name < :beforeName OR (name = :beforeName AND id < :beforeId))  "
                + "ORDER BY name DESC,id DESC "
                + "LIMIT :limit"
                + ") last_rows_subquery ORDER BY name,id",
        connectionType = POSTGRES)
    List<String> listBefore(
        @Define("table") String table,
        @BindMap Map<String, ?> params,
        @Define("mysqlCond") String mysqlCond,
        @Define("psqlCond") String psqlCond,
        @Bind("limit") int limit,
        @Bind("beforeName") String beforeName,
        @Bind("beforeId") String beforeId);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT json FROM <table> <mysqlCond> AND (<table>.name > :afterName OR (<table>.name = :afterName AND <table>.id > :afterId))  ORDER BY name,id LIMIT :limit",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT json FROM <table> <psqlCond> AND (<table>.name > :afterName OR (<table>.name = :afterName AND <table>.id > :afterId))  ORDER BY name,id LIMIT :limit",
        connectionType = POSTGRES)
    List<String> listAfter(
        @Define("table") String table,
        @BindMap Map<String, ?> params,
        @Define("mysqlCond") String mysqlCond,
        @Define("psqlCond") String psqlCond,
        @Bind("limit") int limit,
        @Bind("afterName") String afterName,
        @Bind("afterId") String afterId);

    @ConnectionAwareSqlQuery(
        value = "SELECT json FROM doc_store WHERE name = :name AND entityType = 'EmailTemplate'",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value = "SELECT json FROM doc_store WHERE name = :name AND entityType = 'EmailTemplate'",
        connectionType = POSTGRES)
    String fetchEmailTemplateByName(@Bind("name") String name);

    @ConnectionAwareSqlQuery(
        value = "SELECT json FROM doc_store WHERE entityType = 'EmailTemplate'",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value = "SELECT json FROM doc_store WHERE entityType = 'EmailTemplate'",
        connectionType = POSTGRES)
    List<String> fetchAllEmailTemplates();

    @ConnectionAwareSqlUpdate(
        value = "DELETE FROM doc_store WHERE entityType = 'EmailTemplate'",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value = "DELETE FROM doc_store WHERE entityType = 'EmailTemplate'",
        connectionType = POSTGRES)
    void deleteEmailTemplates();
  }

  interface LearningResourceDAO extends EntityDAO<LearningResource> {
    @Override
    default String getTableName() {
      return "learning_resource_entity";
    }

    @Override
    default Class<LearningResource> getEntityClass() {
      return LearningResource.class;
    }

    @Override
    default String getNameHashColumn() {
      return "fqnHash";
    }
  }

  interface ContextMemoryDAO extends EntityDAO<ContextMemory> {
    // Usage and outcome counters are server telemetry: a metadata write keeps the stored values
    // (ADR:2026-10-10-memory-content-recency-and-usage-are-independent-of-review-writes).
    String MYSQL_PRESERVING_TELEMETRY =
        "UPDATE context_memory SET json = JSON_SET(:json, '$.usageCount', "
            + "COALESCE(CAST(NULLIF(json ->> '$.usageCount', 'null') AS UNSIGNED), 0), "
            + "'$.lastUsedAt', JSON_EXTRACT(json, '$.lastUsedAt'), "
            + "'$.outcomes', JSON_EXTRACT(json, '$.outcomes')), nameHash = :nameHash ";
    String POSTGRES_PRESERVING_TELEMETRY =
        "UPDATE context_memory SET json = :json::jsonb || jsonb_build_object("
            + "'usageCount', COALESCE((json->>'usageCount')::int, 0), "
            + "'lastUsedAt', json->'lastUsedAt', "
            + "'outcomes', json->'outcomes'), nameHash = :nameHash ";

    @ConnectionAwareSqlUpdate(
        value = MYSQL_PRESERVING_TELEMETRY + "WHERE id = :id",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value = POSTGRES_PRESERVING_TELEMETRY + "WHERE id = :id",
        connectionType = POSTGRES)
    int updatePreservingUsage(
        @BindUUID("id") UUID id,
        @BindFQN("nameHash") String fullyQualifiedName,
        @BindJson("json") String json);

    @ConnectionAwareSqlUpdate(
        value =
            MYSQL_PRESERVING_TELEMETRY
                + "WHERE id = :id "
                + "AND JSON_UNQUOTE(JSON_EXTRACT(json, '$.version')) = :version "
                + "AND JSON_EXTRACT(json, '$.updatedAt') = :updatedAt",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            POSTGRES_PRESERVING_TELEMETRY
                + "WHERE id = :id AND json->>'version' = :version "
                + "AND (json->>'updatedAt')::bigint = :updatedAt",
        connectionType = POSTGRES)
    int updateWithVersionAndTimestamp(
        @BindUUID("id") UUID id,
        @BindFQN("nameHash") String fullyQualifiedName,
        @BindJson("json") String json,
        @Bind("version") String version,
        @Bind("updatedAt") Long updatedAt);

    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE context_memory SET json = JSON_SET(json, '$.usageCount', "
                + "COALESCE(CAST(NULLIF(json ->> '$.usageCount', 'null') AS UNSIGNED), 0) + 1, "
                + "'$.lastUsedAt', GREATEST(COALESCE(CAST(NULLIF(json ->> '$.lastUsedAt', 'null') AS UNSIGNED), 0), :usedAt)) "
                + "WHERE id = :id AND deleted = FALSE",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE context_memory SET json = json || jsonb_build_object("
                + "'usageCount', COALESCE((json->>'usageCount')::int, 0) + 1, "
                + "'lastUsedAt', GREATEST(COALESCE((json->>'lastUsedAt')::bigint, 0), :usedAt)) "
                + "WHERE id = :id AND deleted = FALSE",
        connectionType = POSTGRES)
    int recordUsage(@BindUUID("id") UUID id, @Bind("usedAt") long usedAt);

    // Absolute counts from one recount; an older recount never overwrites a newer one.
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE context_memory SET json = JSON_SET(json, '$.outcomes', CAST(:outcomes AS JSON)) "
                + "WHERE id = :id AND deleted = FALSE "
                + "AND COALESCE(CAST(NULLIF(json ->> '$.outcomes.countedAt', 'null') AS UNSIGNED), 0) "
                + "<= :countedAt",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE context_memory SET json = jsonb_set(json, '{outcomes}', :outcomes::jsonb, true) "
                + "WHERE id = :id AND deleted = FALSE "
                + "AND COALESCE((json->'outcomes'->>'countedAt')::bigint, 0) <= :countedAt",
        connectionType = POSTGRES)
    int recordOutcomes(
        @BindUUID("id") UUID id,
        @BindJson("outcomes") String outcomes,
        @Bind("countedAt") long countedAt);

    // Memories extracted from the given documents in one status, live only, newest first; the
    // status is filtered here so other candidates do not fill the limit.
    @ConnectionAwareSqlQuery(
        value =
            "SELECT id FROM context_memory WHERE id IN (SELECT toId FROM entity_relationship "
                + "WHERE fromId IN (<fileIds>) AND fromEntity = 'contextFile' "
                + "AND toEntity = 'contextMemory' AND relation = :relation AND deleted = FALSE) "
                + "AND deleted = FALSE AND json ->> '$.entityStatus' = :status "
                + "ORDER BY updatedAt DESC LIMIT :limit",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT id FROM context_memory WHERE id IN (SELECT toId FROM entity_relationship "
                + "WHERE fromId IN (<fileIds>) AND fromEntity = 'contextFile' "
                + "AND toEntity = 'contextMemory' AND relation = :relation AND deleted = FALSE) "
                + "AND deleted = FALSE AND json->>'entityStatus' = :status "
                + "ORDER BY updatedAt DESC LIMIT :limit",
        connectionType = POSTGRES)
    List<String> listExtractedFromFiles(
        @BindList("fileIds") List<String> fileIds,
        @Bind("relation") int relation,
        @Bind("status") String status,
        @Bind("limit") int limit);

    @Override
    default String getTableName() {
      return "context_memory";
    }

    @Override
    default Class<ContextMemory> getEntityClass() {
      return ContextMemory.class;
    }

    @Override
    default String getNameHashColumn() {
      return "nameHash";
    }
  }

  interface SuggestionDAO {
    default String getTableName() {
      return "suggestions";
    }

    @ConnectionAwareSqlUpdate(
        value = "INSERT INTO suggestions(fqnHash, json) VALUES (:fqnHash, :json)",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value = "INSERT INTO suggestions(fqnHash, json) VALUES (:fqnHash, :json :: jsonb)",
        connectionType = POSTGRES)
    void insert(@BindFQN("fqnHash") String fullyQualifiedName, @BindJson("json") String json);

    @ConnectionAwareSqlUpdate(
        value = "UPDATE suggestions SET json = :json where id = :id",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value = "UPDATE suggestions SET json = (:json :: jsonb) where id = :id",
        connectionType = POSTGRES)
    void update(@BindUUID("id") UUID id, @BindJson("json") String json);

    @SqlQuery("SELECT json FROM suggestions WHERE id = :id")
    String findById(@BindUUID("id") UUID id);

    @SqlUpdate("DELETE FROM suggestions WHERE id = :id")
    void delete(@BindUUID("id") UUID id);

    @SqlUpdate("DELETE FROM suggestions WHERE fqnHash = :fqnHash")
    void deleteByFQN(@BindUUID("fqnHash") String fullyQualifiedName);

    @ConnectionAwareSqlUpdate(
        value =
            "DELETE FROM suggestions suggestions WHERE JSON_EXTRACT(json, '$.createdBy.id') = :createdBy",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value = "DELETE FROM suggestions suggestions WHERE json #>> '{createdBy,id}' = :createdBy",
        connectionType = POSTGRES)
    void deleteByCreatedBy(@BindUUID("createdBy") UUID id);

    @SqlQuery("SELECT json FROM suggestions <condition> ORDER BY updatedAt DESC LIMIT :limit")
    List<String> list(
        @Bind("limit") int limit,
        @Define("condition") String condition,
        @BindMap Map<String, String> params);

    @ConnectionAwareSqlQuery(
        value = "SELECT count(*) FROM suggestions <mysqlCond>",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value = "SELECT count(*) FROM suggestions <postgresCond>",
        connectionType = POSTGRES)
    int listCount(
        @Define("mysqlCond") String mysqlCond,
        @Define("postgresCond") String postgresCond,
        @BindMap Map<String, String> params);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT json FROM ("
                + "SELECT updatedAt, json FROM suggestions <mysqlCond> "
                + "ORDER BY updatedAt DESC "
                + "LIMIT :limit"
                + ") last_rows_subquery ORDER BY updatedAt",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT json FROM ("
                + "SELECT updatedAt, json FROM suggestions <psqlCond> "
                + "ORDER BY updatedAt DESC "
                + "LIMIT :limit"
                + ") last_rows_subquery ORDER BY updatedAt",
        connectionType = POSTGRES)
    List<String> listBefore(
        @Define("mysqlCond") String mysqlCond,
        @Define("psqlCond") String psqlCond,
        @Bind("limit") int limit,
        @Bind("before") String before,
        @BindMap Map<String, String> params);

    @ConnectionAwareSqlQuery(
        value = "SELECT json FROM suggestions <mysqlCond>  ORDER BY updatedAt DESC LIMIT :limit",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value = "SELECT json FROM suggestions <psqlCond>  ORDER BY updatedAt DESC LIMIT :limit",
        connectionType = POSTGRES)
    List<String> listAfter(
        @Define("mysqlCond") String mysqlCond,
        @Define("psqlCond") String psqlCond,
        @Bind("limit") int limit,
        @Bind("after") String after,
        @BindMap Map<String, String> params);
  }

  interface APICollectionDAO extends EntityDAO<APICollection> {
    @Override
    default String getTableName() {
      return "api_collection_entity";
    }

    @Override
    default Class<APICollection> getEntityClass() {
      return APICollection.class;
    }

    @Override
    default String getNameHashColumn() {
      return "fqnHash";
    }
  }

  interface APIEndpointDAO extends EntityDAO<APIEndpoint> {
    @Override
    default String getTableName() {
      return "api_endpoint_entity";
    }

    @Override
    default Class<APIEndpoint> getEntityClass() {
      return APIEndpoint.class;
    }

    @Override
    default String getNameHashColumn() {
      return "fqnHash";
    }
  }

  interface WorkflowDefinitionDAO extends EntityDAO<WorkflowDefinition> {
    @Override
    default String getTableName() {
      return "workflow_definition_entity";
    }

    @Override
    default Class<WorkflowDefinition> getEntityClass() {
      return WorkflowDefinition.class;
    }

    @Override
    default String getNameHashColumn() {
      return "fqnHash";
    }
  }

  interface WorkflowInstanceTimeSeriesDAO extends EntityTimeSeriesDAO {
    @Override
    default String getTimeSeriesTableName() {
      return "workflow_instance_time_series";
    }

    /** The change request each of these runs reviews, for the runs that record one. */
    @ConnectionAwareSqlQuery(
        value =
            "SELECT id, JSON_UNQUOTE(JSON_EXTRACT(json, CONCAT('$.variables.', :variable))) AS "
                + "changeRequestId FROM workflow_instance_time_series WHERE id IN (<ids>) "
                + "AND JSON_EXTRACT(json, CONCAT('$.variables.', :variable)) IS NOT NULL",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT id, json -> 'variables' ->> :variable AS changeRequestId "
                + "FROM workflow_instance_time_series WHERE id IN (<ids>) "
                + "AND json -> 'variables' ->> :variable IS NOT NULL",
        connectionType = POSTGRES)
    @RegisterRowMapper(RunRequestMapper.class)
    List<RunRequest> listRunRequests(
        @BindList("ids") List<String> ids, @Bind("variable") String variable);

    record RunRequest(String runId, String changeRequestId) {}

    class RunRequestMapper implements RowMapper<RunRequest> {
      @Override
      public RunRequest map(ResultSet rs, StatementContext ctx) throws SQLException {
        return new RunRequest(rs.getString("id"), rs.getString("changeRequestId"));
      }
    }

    /**
     * Repoint the workflow-instance {@code relatedEntity} (the {@code entityLink} the history card
     * filters by) for an entire moved subtree in one set-based statement: the moved term itself
     * (exact {@code oldLink}) plus every descendant ({@code entityLink LIKE oldChildPrefix}). The
     * stem swap rewrites {@code <#E::type::oldFqn} to {@code <#E::type::newFqn} for both. The
     * {@code .}-suffixed prefix is collision-safe (a move of {@code a.b} never touches sibling
     * {@code a.bc}), matching the existing {@code renameByToFQNPrefix} pattern.
     */
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE workflow_instance_time_series "
                + "SET json = JSON_SET(json, '$.variables.global_relatedEntity', "
                + "REPLACE(JSON_UNQUOTE(JSON_EXTRACT(json, '$.variables.global_relatedEntity')), :oldStem, :newStem)) "
                + "WHERE entityLink = :oldLink OR entityLink LIKE :oldChildPrefix",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE workflow_instance_time_series "
                + "SET json = jsonb_set(json, '{variables,global_relatedEntity}', "
                + "to_jsonb(REPLACE(json->'variables'->>'global_relatedEntity', :oldStem, :newStem))) "
                + "WHERE entityLink = :oldLink OR entityLink LIKE :oldChildPrefix",
        connectionType = POSTGRES)
    int repointRelatedEntitySubtree(
        @Bind("oldLink") String oldLink,
        @Bind("oldChildPrefix") String oldChildPrefix,
        @Bind("oldStem") String oldStem,
        @Bind("newStem") String newStem);

    /**
     * Sets {@code variables.stopRequest} on an instance in {@code runningStatus} or {@code
     * exceptionStatus} whose process has not ended, see {@link #markProcessEnded}, leaving the rest
     * of the document as it is in the database, so a concurrent end-of-process write is never
     * overwritten. A missing or non-object {@code variables} becomes an object first: a nested set on
     * a missing parent matches the row but writes nothing. Returns the rows updated.
     */
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE workflow_instance_time_series "
                + "SET json = JSON_SET(json, '$.variables', JSON_SET("
                + "IF(JSON_TYPE(JSON_EXTRACT(json, '$.variables')) = 'OBJECT', "
                + "JSON_EXTRACT(json, '$.variables'), JSON_OBJECT()), "
                + "'$.stopRequest', CAST(:stopRequest AS JSON))) "
                + "WHERE id = :id AND status IN (:runningStatus, :exceptionStatus) "
                + "AND JSON_EXTRACT(json, '$.variables.processEnded') IS NULL",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE workflow_instance_time_series "
                + "SET json = jsonb_set(json, '{variables}', "
                + "(CASE WHEN jsonb_typeof(json -> 'variables') = 'object' "
                + "THEN json -> 'variables' ELSE CAST('{}' AS jsonb) END) "
                + "|| jsonb_build_object('stopRequest', CAST(:stopRequest AS jsonb))) "
                + "WHERE id = :id AND status IN (:runningStatus, :exceptionStatus) "
                + "AND json #> '{variables,processEnded}' IS NULL",
        connectionType = POSTGRES)
    int requestStop(
        @Bind("id") String id,
        @BindJson("stopRequest") String stopRequest,
        @Bind("runningStatus") String runningStatus,
        @Bind("exceptionStatus") String exceptionStatus);

    /**
     * Sets {@code variables.processEnded} once the instance's process has ended, which {@link
     * #requestStop} then refuses. An EXCEPTION recorded for a failed job attempt that Flowable
     * retries has no such mark, so a stop request still lands while the process runs on. A missing
     * or non-object {@code variables} becomes an object first, as in {@link #requestStop}.
     */
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE workflow_instance_time_series "
                + "SET json = JSON_SET(json, '$.variables', JSON_SET("
                + "IF(JSON_TYPE(JSON_EXTRACT(json, '$.variables')) = 'OBJECT', "
                + "JSON_EXTRACT(json, '$.variables'), JSON_OBJECT()), "
                + "'$.processEnded', CAST('true' AS JSON))) "
                + "WHERE id = :id",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE workflow_instance_time_series "
                + "SET json = jsonb_set(json, '{variables}', "
                + "(CASE WHEN jsonb_typeof(json -> 'variables') = 'object' "
                + "THEN json -> 'variables' ELSE CAST('{}' AS jsonb) END) "
                + "|| jsonb_build_object('processEnded', true)) "
                + "WHERE id = :id",
        connectionType = POSTGRES)
    int markProcessEnded(@Bind("id") String id);

    /**
     * Records how an instance ended by setting only {@code status} and {@code endedAt}; {@code
     * variables}, including a stop request written concurrently, and any exception are kept.
     */
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE workflow_instance_time_series "
                + "SET json = JSON_SET(json, '$.status', :status, '$.endedAt', :endedAt) "
                + "WHERE id = :id",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE workflow_instance_time_series "
                + "SET json = json || jsonb_build_object('status', CAST(:status AS text), "
                + "'endedAt', CAST(:endedAt AS bigint)) "
                + "WHERE id = :id",
        connectionType = POSTGRES)
    int recordEnd(
        @Bind("id") String id, @Bind("status") String status, @Bind("endedAt") long endedAt);

    /**
     * {@link #recordEnd} that also sets {@code exception}. Kept separate so a missing exception is
     * never written as JSON null, which the generated {@code exceptionStacktrace} column would read
     * back as the text {@code null}.
     */
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE workflow_instance_time_series "
                + "SET json = JSON_SET(json, '$.status', :status, '$.endedAt', :endedAt, "
                + "'$.exception', :exception) "
                + "WHERE id = :id",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE workflow_instance_time_series "
                + "SET json = json || jsonb_build_object('status', CAST(:status AS text), "
                + "'endedAt', CAST(:endedAt AS bigint), 'exception', CAST(:exception AS text)) "
                + "WHERE id = :id",
        connectionType = POSTGRES)
    int recordEndWithException(
        @Bind("id") String id,
        @Bind("status") String status,
        @Bind("endedAt") long endedAt,
        @Bind("exception") String exception);

    /**
     * Records how a run ended from outside it (superseded or cancelled) by setting only {@code
     * status}, {@code endedAt} and {@code variables.terminationReason}, so an approval step or stop
     * request written concurrently is kept. A missing or non-object {@code variables} becomes an
     * object first.
     */
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE workflow_instance_time_series "
                + "SET json = JSON_SET(json, '$.status', :status, '$.endedAt', :endedAt, "
                + "'$.variables', JSON_SET("
                + "IF(JSON_TYPE(JSON_EXTRACT(json, '$.variables')) = 'OBJECT', "
                + "JSON_EXTRACT(json, '$.variables'), JSON_OBJECT()), "
                + "'$.terminationReason', :reason)) "
                + "WHERE id = :id",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE workflow_instance_time_series "
                + "SET json = jsonb_set(json || jsonb_build_object('status', CAST(:status AS text), "
                + "'endedAt', CAST(:endedAt AS bigint)), '{variables}', "
                + "(CASE WHEN jsonb_typeof(json -> 'variables') = 'object' "
                + "THEN json -> 'variables' ELSE CAST('{}' AS jsonb) END) "
                + "|| jsonb_build_object('terminationReason', CAST(:reason AS text))) "
                + "WHERE id = :id",
        connectionType = POSTGRES)
    int recordEndFromOutside(
        @Bind("id") String id,
        @Bind("status") String status,
        @Bind("endedAt") long endedAt,
        @Bind("reason") String reason);

    /**
     * Appends one decided approval step to the instance's {@code variables.approvals}, leaving the
     * rest of the document as it is in the database, so a concurrent status or stop-request write
     * is never overwritten. A missing or non-object {@code variables}, or a missing or non-array
     * {@code approvals}, is created first. Kept under {@code variables}, which every server version
     * reads as a free-form map, so a run stays readable by the previous version during a rolling
     * upgrade.
     */
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE workflow_instance_time_series "
                + "SET json = JSON_SET(json, '$.variables', JSON_SET("
                + "IF(JSON_TYPE(JSON_EXTRACT(json, '$.variables')) = 'OBJECT', "
                + "JSON_EXTRACT(json, '$.variables'), JSON_OBJECT()), "
                + "'$.approvals', JSON_ARRAY_APPEND("
                + "IF(JSON_TYPE(JSON_EXTRACT(json, '$.variables.approvals')) = 'ARRAY', "
                + "JSON_EXTRACT(json, '$.variables.approvals'), JSON_ARRAY()), "
                + "'$', CAST(:approval AS JSON)))) "
                + "WHERE id = :id",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE workflow_instance_time_series "
                + "SET json = jsonb_set(json, '{variables}', "
                + "(CASE WHEN jsonb_typeof(json -> 'variables') = 'object' "
                + "THEN json -> 'variables' ELSE CAST('{}' AS jsonb) END) "
                + "|| jsonb_build_object('approvals', "
                + "(CASE WHEN jsonb_typeof(json #> '{variables,approvals}') = 'array' "
                + "THEN json #> '{variables,approvals}' ELSE CAST('[]' AS jsonb) END) "
                + "|| jsonb_build_array(CAST(:approval AS jsonb)))) "
                + "WHERE id = :id",
        connectionType = POSTGRES)
    int appendApproval(@Bind("id") String id, @BindJson("approval") String approval);

    record ExpiredRun(String id, long timestamp) {}

    /** A keyset cursor over expired runs: the page after {@code (afterTs, afterId)}. */
    record ExpiredRunPage(long cutoffTs, long afterTs, String afterId, int limit) {
      public static ExpiredRunPage first(long cutoffTs, int limit) {
        return new ExpiredRunPage(cutoffTs, 0, "", limit);
      }

      public ExpiredRunPage after(ExpiredRun run) {
        return new ExpiredRunPage(cutoffTs, run.timestamp(), run.id(), limit);
      }
    }

    class ExpiredRunMapper implements RowMapper<ExpiredRun> {
      @Override
      public ExpiredRun map(ResultSet rs, StatementContext ctx) throws SQLException {
        return new ExpiredRun(rs.getString("id"), rs.getLong("timestamp"));
      }
    }

    /**
     * One keyset page, oldest first, of the runs Data Retention may delete: started before {@code
     * cutoffTs}, past the {@code (afterTs, afterId)} cursor, ended, with no live Flowable process,
     * and followed by a newer run of the same workflow for the same entity, so every entity keeps
     * its latest run of each workflow. The status alone does not prove a run has stopped: a
     * superseded or cancelled run is marked before its process is deleted, and that delete may
     * fail, while an EXCEPTION run may still be retried. Flowable keys every process a run starts
     * by the run id, so no ACT_RU_EXECUTION row with that business key (ACT_IDX_EXEC_BUSKEY) means
     * nothing can still write to the run. The newer-run probe matches the key of
     * idx_wf_instance_entity_link (2.0.7 migration), so it is an index lookup rather than a scan. {@code timestamp >= :afterTs} repeats the cursor as a
     * plain range: PostgreSQL cannot start an index scan from the OR alone, and without it every
     * page would walk the timestamp index from the oldest run, past everything already deleted.
     */
    @ConnectionAwareSqlQuery(
        value =
            "SELECT i.id, i.timestamp FROM workflow_instance_time_series i "
                + "WHERE i.timestamp < :cutoffTs AND i.timestamp >= :afterTs "
                + "AND (i.timestamp > :afterTs OR (i.timestamp = :afterTs AND i.id > :afterId)) "
                + "AND i.status IN (<endedStatuses>) "
                + "AND NOT EXISTS (SELECT 1 FROM ACT_RU_EXECUTION e WHERE e.BUSINESS_KEY_ = i.id) "
                + "AND EXISTS (SELECT 1 FROM workflow_instance_time_series n "
                + "WHERE n.workflowDefinitionId = i.workflowDefinitionId "
                + "AND n.entityLinkHash = i.entityLinkHash AND n.timestamp > i.timestamp) "
                + "ORDER BY i.timestamp, i.id LIMIT :limit",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT i.id, i.timestamp FROM workflow_instance_time_series i "
                + "WHERE i.timestamp < :cutoffTs AND i.timestamp >= :afterTs "
                + "AND (i.timestamp > :afterTs OR (i.timestamp = :afterTs AND i.id > :afterId)) "
                + "AND i.status IN (<endedStatuses>) "
                + "AND NOT EXISTS (SELECT 1 FROM ACT_RU_EXECUTION e WHERE e.BUSINESS_KEY_ = i.id) "
                + "AND EXISTS (SELECT 1 FROM workflow_instance_time_series n "
                + "WHERE n.workflowDefinitionId = i.workflowDefinitionId "
                + "AND md5(COALESCE(n.entityLink, '')) = md5(COALESCE(i.entityLink, '')) "
                + "AND n.timestamp > i.timestamp) "
                + "ORDER BY i.timestamp, i.id LIMIT :limit",
        connectionType = POSTGRES)
    @RegisterRowMapper(ExpiredRunMapper.class)
    List<ExpiredRun> listExpiredRuns(
        @BindMethods ExpiredRunPage page, @BindList("endedStatuses") List<String> endedStatuses);

    @SqlUpdate("DELETE FROM workflow_instance_time_series WHERE id IN (<ids>)")
    int deleteByIds(@BindList("ids") List<String> ids);
  }

  interface WorkflowInstanceStateTimeSeriesDAO extends EntityTimeSeriesDAO {
    @Override
    default String getTimeSeriesTableName() {
      return "workflow_instance_state_time_series";
    }

    @SqlQuery(
        value =
            "SELECT json FROM workflow_instance_state_time_series "
                + "WHERE workflowInstanceId = :workflowInstanceId AND stage = :stage ORDER BY timestamp DESC")
    List<String> listWorkflowInstanceStateForStage(
        @Bind("workflowInstanceId") String workflowInstanceId, @Bind("stage") String stage);

    @SqlQuery(
        value =
            "SELECT json FROM workflow_instance_state_time_series "
                + "WHERE workflowInstanceId = :workflowInstanceId ORDER BY timestamp ASC")
    List<String> listAllStatesForInstance(@Bind("workflowInstanceId") String workflowInstanceId);

    @SqlQuery(
        value =
            "SELECT workflowInstanceId FROM workflow_instance_state_time_series "
                + "WHERE workflowInstanceExecutionId = :workflowInstanceExecutionId "
                + "ORDER BY timestamp ASC LIMIT 1")
    String findWorkflowInstanceIdByExecutionId(
        @Bind("workflowInstanceExecutionId") String workflowInstanceExecutionId);

    @SqlUpdate(
        "DELETE FROM workflow_instance_state_time_series WHERE workflowInstanceId IN (<ids>)")
    int deleteByWorkflowInstanceIds(@BindList("ids") List<String> ids);
  }

  interface RecognizerFeedbackDAO {
    @ConnectionAwareSqlUpdate(
        value = "INSERT INTO recognizer_feedback_entity(json) VALUES (:json)",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value = "INSERT INTO recognizer_feedback_entity(json) VALUES (:json :: jsonb)",
        connectionType = POSTGRES)
    void insert(@BindJson("json") String json);

    @SqlQuery("SELECT json FROM recognizer_feedback_entity WHERE id = :id")
    String findById(@BindUUID("id") UUID id);

    @ConnectionAwareSqlUpdate(
        value = "UPDATE recognizer_feedback_entity SET json = :json WHERE id = :id",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value = "UPDATE recognizer_feedback_entity SET json = :json :: jsonb WHERE id = :id",
        connectionType = POSTGRES)
    void update(@BindUUID("id") UUID id, @BindJson("json") String json);

    @SqlQuery("SELECT json FROM recognizer_feedback_entity WHERE entityLink = :entityLink")
    List<String> findByEntityLink(@Bind("entityLink") String entityLink);

    @SqlQuery("SELECT json FROM recognizer_feedback_entity WHERE tagFQN = :tagFQN")
    List<String> findByTagFQN(@Bind("tagFQN") String tagFQN);

    @SqlQuery("SELECT json FROM recognizer_feedback_entity WHERE status = :status")
    List<String> findByStatus(@Bind("status") String status);

    @SqlQuery("SELECT count(id) FROM recognizer_feedback_entity")
    int count();

    @SqlUpdate("DELETE FROM recognizer_feedback_entity WHERE id = :id")
    void delete(@BindUUID("id") UUID id);
  }
}
