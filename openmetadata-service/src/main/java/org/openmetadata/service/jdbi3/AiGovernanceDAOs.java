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

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jdbi.v3.sqlobject.CreateSqlObject;
import org.jdbi.v3.sqlobject.config.KeyColumn;
import org.jdbi.v3.sqlobject.config.RegisterConstructorMapper;
import org.jdbi.v3.sqlobject.config.ValueColumn;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.customizer.Define;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlQuery;
import org.openmetadata.service.jdbi3.locator.ConnectionAwareSqlUpdate;
import org.openmetadata.service.util.jdbi.BindFQN;
import org.openmetadata.service.util.jdbi.BindJson;
import org.openmetadata.service.util.jdbi.BindUUID;

public interface AiGovernanceDAOs {
  @CreateSqlObject
  AIApplicationDAO aiApplicationDAO();

  @CreateSqlObject
  AISkillDAO aiSkillDAO();

  @CreateSqlObject
  LLMModelDAO llmModelDAO();

  @CreateSqlObject
  PromptTemplateDAO promptTemplateDAO();

  @CreateSqlObject
  AgentExecutionDAO agentExecutionDAO();

  @CreateSqlObject
  AIGovernancePolicyDAO aiGovernancePolicyDAO();

  @CreateSqlObject
  AIGovernanceFrameworkDAO aiGovernanceFrameworkDAO();

  @CreateSqlObject
  AIFrameworkControlDAO aiFrameworkControlDAO();

  @CreateSqlObject
  AuditReportDAO auditReportDAO();

  @CreateSqlObject
  McpServerDAO mcpServerDAO();

  @CreateSqlObject
  McpExecutionDAO mcpExecutionDAO();

  @CreateSqlObject
  LLMServiceDAO llmServiceDAO();

  @CreateSqlObject
  McpServiceDAO mcpServiceDAO();

  interface AIGovernanceFrameworkDAO
      extends EntityDAO<org.openmetadata.schema.entity.ai.AIGovernanceFramework> {
    @Override
    default String getTableName() {
      return "ai_governance_framework_entity";
    }

    @Override
    default Class<org.openmetadata.schema.entity.ai.AIGovernanceFramework> getEntityClass() {
      return org.openmetadata.schema.entity.ai.AIGovernanceFramework.class;
    }

    @Override
    default String getNameHashColumn() {
      return "fqnHash";
    }
  }

  interface AIFrameworkControlDAO
      extends EntityDAO<org.openmetadata.schema.entity.ai.AIFrameworkControl> {
    @Override
    default String getTableName() {
      return "ai_framework_control_entity";
    }

    @Override
    default Class<org.openmetadata.schema.entity.ai.AIFrameworkControl> getEntityClass() {
      return org.openmetadata.schema.entity.ai.AIFrameworkControl.class;
    }

    @Override
    default String getNameHashColumn() {
      return "fqnHash";
    }
  }

  /**
   * Any write to {@code audit_report_entity} through {@code CollectionDAO.auditReportDAO()} that
   * bypasses {@link EntityRepository} ({@link #claimQueued}, {@link #completeRunning}, {@link
   * #failRunning}, {@link #requeueStaleRunning}, or any future direct update) must call {@link
   * EntityRepository#invalidateCacheForEntity(String, java.util.UUID, String)} with {@code
   * Entity.AUDIT_REPORT} after the write so L1 and Redis caches never serve stale payloads.
   */
  interface AuditReportDAO extends EntityDAO<org.openmetadata.schema.entity.ai.AuditReport> {
    @Override
    default String getTableName() {
      return "audit_report_entity";
    }

    @Override
    default Class<org.openmetadata.schema.entity.ai.AuditReport> getEntityClass() {
      return org.openmetadata.schema.entity.ai.AuditReport.class;
    }

    @Override
    default String getNameHashColumn() {
      return "fqnHash";
    }

    /**
     * Atomically claims a Queued report for this node, flipping it to Running only if it is still
     * Queued. Returns 1 for the single winning caller and 0 for losers, so concurrent recovery
     * re-drives across pods generate the pack exactly once.
     */
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE audit_report_entity SET json = JSON_SET(json, '$.status', 'Running', '$.runningOn', :runningOn, '$.startedAt', :startedAt) "
                + "WHERE id = :id AND status = 'Queued'",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE audit_report_entity SET json = json || jsonb_build_object('status', 'Running', 'runningOn', CAST(:runningOn AS text), 'startedAt', CAST(:startedAt AS bigint)) "
                + "WHERE id = :id AND status = 'Queued'",
        connectionType = POSTGRES)
    int claimQueued(
        @Bind("id") String id,
        @Bind("runningOn") String runningOn,
        @Bind("startedAt") long startedAt);

    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE audit_report_entity SET json = JSON_SET(json, '$.status', 'Completed', '$.completedAt', :completedAt, '$.artifacts', CAST(:artifacts AS JSON), '$.manifest', CAST(:manifest AS JSON), '$.updatedAt', :completedAt, '$.updatedBy', :updatedBy) "
                + "WHERE id = :id AND status = 'Running' AND json ->> '$.runningOn' = :runningOn",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE audit_report_entity SET json = json || jsonb_build_object('status', 'Completed', 'completedAt', CAST(:completedAt AS bigint), 'artifacts', CAST(:artifacts AS jsonb), 'manifest', CAST(:manifest AS jsonb), 'updatedAt', CAST(:completedAt AS bigint), 'updatedBy', CAST(:updatedBy AS text)) "
                + "WHERE id = :id AND status = 'Running' AND json->>'runningOn' = :runningOn",
        connectionType = POSTGRES)
    int completeRunning(
        @Bind("id") String id,
        @Bind("runningOn") String runningOn,
        @Bind("completedAt") long completedAt,
        @BindJson("artifacts") String artifacts,
        @BindJson("manifest") String manifest,
        @Bind("updatedBy") String updatedBy);

    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE audit_report_entity SET json = JSON_SET(json, '$.status', 'Failed', '$.completedAt', :completedAt, '$.failureReason', :failureReason, '$.updatedAt', :completedAt, '$.updatedBy', :updatedBy) "
                + "WHERE id = :id AND status = 'Running' AND json ->> '$.runningOn' = :runningOn",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE audit_report_entity SET json = json || jsonb_build_object('status', 'Failed', 'completedAt', CAST(:completedAt AS bigint), 'failureReason', CAST(:failureReason AS text), 'updatedAt', CAST(:completedAt AS bigint), 'updatedBy', CAST(:updatedBy AS text)) "
                + "WHERE id = :id AND status = 'Running' AND json->>'runningOn' = :runningOn",
        connectionType = POSTGRES)
    int failRunning(
        @Bind("id") String id,
        @Bind("runningOn") String runningOn,
        @Bind("completedAt") long completedAt,
        @Bind("failureReason") String failureReason,
        @Bind("updatedBy") String updatedBy);

    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE audit_report_entity SET json = JSON_REMOVE(JSON_SET(json, '$.status', 'Queued', '$.updatedAt', :updatedAt, '$.updatedBy', :updatedBy), '$.runningOn', '$.startedAt') "
                + "WHERE id = :id AND status = 'Running' AND (JSON_EXTRACT(json, '$.startedAt') IS NULL OR CAST(json ->> '$.startedAt' AS UNSIGNED) < :staleBefore)",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "UPDATE audit_report_entity SET json = (json || jsonb_build_object('status', 'Queued', 'updatedAt', CAST(:updatedAt AS bigint), 'updatedBy', CAST(:updatedBy AS text))) - 'runningOn' - 'startedAt' "
                + "WHERE id = :id AND status = 'Running' AND ((json->>'startedAt') IS NULL OR CAST(json->>'startedAt' AS bigint) < :staleBefore)",
        connectionType = POSTGRES)
    int requeueStaleRunning(
        @Bind("id") String id,
        @Bind("staleBefore") long staleBefore,
        @Bind("updatedAt") long updatedAt,
        @Bind("updatedBy") String updatedBy);

    /** Indexed lookup of an in-flight (Queued/Running) report by its request signature. */
    @SqlQuery(
        "SELECT json FROM audit_report_entity "
            + "WHERE requestSignature = :signature AND status IN ('Queued', 'Running') "
            + "AND (deleted = FALSE OR deleted IS NULL) LIMIT 1")
    String findActiveByRequestSignature(@Bind("signature") String signature);
  }

  interface AIApplicationDAO extends EntityDAO<org.openmetadata.schema.entity.ai.AIApplication> {
    record ApplicationUse(UUID assetId, UUID applicationId) {}

    @SqlQuery(
        """
        SELECT DISTINCT toId AS assetId, fromId AS applicationId FROM entity_relationship
        WHERE toId IN (<ids>) AND toEntity = :assetType AND fromEntity = 'aiApplication'
          AND relation = :uses AND relationType IN (<sources>) AND deleted = FALSE
        """)
    @RegisterConstructorMapper(ApplicationUse.class)
    List<ApplicationUse> findApplicationUses(
        @BindList("ids") List<String> ids,
        @Bind("assetType") String assetType,
        @Bind("uses") int uses,
        @BindList("sources") List<String> sources);

    @SqlQuery(
        """
        SELECT id FROM ai_application_entity WHERE id IN (<ids>) AND (deleted = FALSE OR deleted IS NULL)
        ORDER BY id FOR SHARE
        """)
    List<String> lockActiveConsumers(@BindList("ids") List<String> ids);

    @SqlUpdate(
        """
        DELETE FROM entity_relationship WHERE fromId IN (<ids>) AND fromEntity = 'aiApplication'
          AND toEntity IN ('llmModel', 'mcpServer', 'promptTemplate') AND relation = :uses AND relationType = ''
        """)
    void clearApplicationUses(@BindList("ids") List<String> ids, @Bind("uses") int uses);

    @Override
    default String getTableName() {
      return "ai_application_entity";
    }

    @Override
    default Class<org.openmetadata.schema.entity.ai.AIApplication> getEntityClass() {
      return org.openmetadata.schema.entity.ai.AIApplication.class;
    }

    @Override
    default String getNameHashColumn() {
      return "fqnHash";
    }
  }

  interface AISkillDAO extends EntityDAO<AISkill> {
    String TABLE = "ai_registry_skill_entity";
    String LIVE_PACKAGE =
        " FROM entity_extension e JOIN "
            + TABLE
            + " s ON s.id = :id "
            + "WHERE e.id = :id AND e.extension = :extension AND s.deleted = FALSE";

    @SqlQuery("SELECT e.json" + LIVE_PACKAGE)
    String getLivePackage(@BindUUID("id") UUID id, @Bind("extension") String extension);

    @ConnectionAwareSqlQuery(
        value =
            "SELECT EXISTS(SELECT 1"
                + LIVE_PACKAGE
                + " AND :version BETWEEN CAST(e.json->>'$.version' AS DECIMAL(30,1))"
                + " AND CAST(s.json->>'$.version' AS DECIMAL(30,1)))",
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value =
            "SELECT EXISTS(SELECT 1"
                + LIVE_PACKAGE
                + " AND :version BETWEEN (e.json->>'version')::numeric AND (s.json->>'version')::numeric)",
        connectionType = POSTGRES)
    boolean includesReviewVersion(
        @BindUUID("id") UUID id,
        @Bind("extension") String extension,
        @Bind("version") double version);

    String LIVE_HASHES =
        "SELECT s.id, s.fqnHash AS fqn_hash FROM entity_extension e JOIN "
            + TABLE
            + " s ON s.id = ";
    String LIVE_CANDIDATES =
        " WHERE e.id IN (<ids>) AND e.extension = :extension AND s.deleted = FALSE";

    @KeyColumn("id")
    @ValueColumn("fqn_hash")
    @ConnectionAwareSqlQuery(
        value =
            LIVE_HASHES
                + "CONVERT(e.id USING utf8mb4) COLLATE utf8mb4_0900_ai_ci"
                + LIVE_CANDIDATES,
        connectionType = MYSQL)
    @ConnectionAwareSqlQuery(
        value = LIVE_HASHES + "e.id" + LIVE_CANDIDATES,
        connectionType = POSTGRES)
    Map<String, String> getLivePackageNameHashes(
        @BindList("ids") List<String> ids, @Bind("extension") String extension);

    @Override
    default String getTableName() {
      return TABLE;
    }

    @Override
    default Class<AISkill> getEntityClass() {
      return AISkill.class;
    }

    @Override
    default String getNameHashColumn() {
      return "fqnHash";
    }
  }

  interface LLMModelDAO extends EntityDAO<org.openmetadata.schema.entity.ai.LLMModel> {
    @Override
    default String getTableName() {
      return "llm_model_entity";
    }

    @Override
    default Class<org.openmetadata.schema.entity.ai.LLMModel> getEntityClass() {
      return org.openmetadata.schema.entity.ai.LLMModel.class;
    }

    @Override
    default String getNameHashColumn() {
      return "fqnHash";
    }
  }

  interface PromptTemplateDAO extends EntityDAO<org.openmetadata.schema.entity.ai.PromptTemplate> {
    @Override
    default String getTableName() {
      return "prompt_template_entity";
    }

    @Override
    default Class<org.openmetadata.schema.entity.ai.PromptTemplate> getEntityClass() {
      return org.openmetadata.schema.entity.ai.PromptTemplate.class;
    }

    @Override
    default String getNameHashColumn() {
      return "fqnHash";
    }
  }

  interface AgentExecutionDAO extends EntityTimeSeriesDAO {
    @Override
    default String getTimeSeriesTableName() {
      return "agent_execution_entity";
    }

    @Override
    default String getPartitionFieldName() {
      return "agentId";
    }

    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO agent_execution_entity(json) VALUES (:json) AS new_data ON DUPLICATE KEY UPDATE json = new_data.json",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO agent_execution_entity(json) VALUES (:json::jsonb) ON CONFLICT (id) DO UPDATE SET json = EXCLUDED.json",
        connectionType = POSTGRES)
    void insertWithoutExtension(
        @Define("table") String table,
        @BindFQN("entityFQNHash") String entityFQNHash,
        @Bind("jsonSchema") String jsonSchema,
        @BindJson("json") String json);

    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO agent_execution_entity(json) VALUES (:json) AS new_data ON DUPLICATE KEY UPDATE json = new_data.json",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO agent_execution_entity(json) VALUES (:json::jsonb) ON CONFLICT (id) DO UPDATE SET json = EXCLUDED.json",
        connectionType = POSTGRES)
    void insert(
        @Define("table") String table,
        @BindFQN("entityFQNHash") String entityFQNHash,
        @Bind("extension") String extension,
        @Bind("jsonSchema") String jsonSchema,
        @BindJson("json") String json);

    @ConnectionAwareSqlUpdate(
        value =
            "DELETE FROM agent_execution_entity WHERE agentId = :agentId AND timestamp = :timestamp",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "DELETE FROM agent_execution_entity WHERE agentId = :agentId AND timestamp = :timestamp",
        connectionType = POSTGRES)
    void deleteAtTimestamp(
        @BindFQN("agentId") String agentId,
        @Bind("extension") String extension,
        @Bind("timestamp") Long timestamp);

    @SqlQuery("SELECT count(*) FROM agent_execution_entity <cond>")
    int listCount(@Define("cond") String condition);

    @ConnectionAwareSqlUpdate(
        value =
            "DELETE FROM agent_execution_entity "
                + "WHERE id IN ("
                + "  SELECT id FROM ("
                + "    SELECT ae.id FROM agent_execution_entity ae "
                + "    LEFT JOIN ai_application_entity ai ON ae.agentId = ai.id "
                + "    WHERE ai.id IS NULL "
                + "    LIMIT :limit"
                + "  ) sub"
                + ")",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "DELETE FROM agent_execution_entity "
                + "WHERE id IN ("
                + "  SELECT ae.id FROM agent_execution_entity ae "
                + "  LEFT JOIN ai_application_entity ai ON ae.agentId = ai.id "
                + "  WHERE ai.id IS NULL "
                + "  LIMIT :limit"
                + ")",
        connectionType = POSTGRES)
    int deleteOrphanedRecords(@Bind("limit") int limit);
  }

  interface AIGovernancePolicyDAO
      extends EntityDAO<org.openmetadata.schema.entity.ai.AIGovernancePolicy> {
    @Override
    default String getTableName() {
      return "ai_governance_policy_entity";
    }

    @Override
    default Class<org.openmetadata.schema.entity.ai.AIGovernancePolicy> getEntityClass() {
      return org.openmetadata.schema.entity.ai.AIGovernancePolicy.class;
    }

    @Override
    default String getNameHashColumn() {
      return "fqnHash";
    }
  }

  interface McpServerDAO extends EntityDAO<org.openmetadata.schema.entity.ai.McpServer> {
    @Override
    default String getTableName() {
      return "mcp_server_entity";
    }

    @Override
    default Class<org.openmetadata.schema.entity.ai.McpServer> getEntityClass() {
      return org.openmetadata.schema.entity.ai.McpServer.class;
    }

    @Override
    default String getNameHashColumn() {
      return "fqnHash";
    }
  }

  interface McpExecutionDAO extends EntityTimeSeriesDAO {
    @Override
    default String getTimeSeriesTableName() {
      return "mcp_execution_entity";
    }

    @Override
    default String getPartitionFieldName() {
      return "serverId";
    }

    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO <table>(json) VALUES (:json) AS new_data ON DUPLICATE KEY UPDATE json = new_data.json",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO <table>(json) VALUES (:json::jsonb) ON CONFLICT (id) DO UPDATE SET json = EXCLUDED.json",
        connectionType = POSTGRES)
    void insertWithoutExtension(
        @Define("table") String table,
        @BindFQN("entityFQNHash") String entityFQNHash,
        @Bind("jsonSchema") String jsonSchema,
        @BindJson("json") String json);

    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO <table>(json) VALUES (:json) AS new_data ON DUPLICATE KEY UPDATE json = new_data.json",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "INSERT INTO <table>(json) VALUES (:json::jsonb) ON CONFLICT (id) DO UPDATE SET json = EXCLUDED.json",
        connectionType = POSTGRES)
    void insert(
        @Define("table") String table,
        @BindFQN("entityFQNHash") String entityFQNHash,
        @Bind("extension") String extension,
        @Bind("jsonSchema") String jsonSchema,
        @BindJson("json") String json);

    @ConnectionAwareSqlUpdate(
        value = "DELETE FROM <table> WHERE serverId = :serverId AND timestamp = :timestamp",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value = "DELETE FROM <table> WHERE serverId = :serverId AND timestamp = :timestamp",
        connectionType = POSTGRES)
    void deleteAtTimestamp(
        @Define("table") String table,
        @Bind("serverId") String serverId,
        @Bind("extension") String extension,
        @Bind("timestamp") Long timestamp);

    @SqlQuery(
        "SELECT json FROM <table> WHERE serverId = :serverId ORDER BY timestamp DESC LIMIT :limit")
    List<String> listByServerId(
        @Define("table") String table, @Bind("serverId") String serverId, @Bind("limit") int limit);

    @SqlQuery("SELECT count(*) FROM <table> <cond>")
    int listCount(@Define("table") String table, @Define("cond") String condition);

    @ConnectionAwareSqlUpdate(
        value = "DELETE FROM <table> WHERE serverId = :serverId",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value = "DELETE FROM <table> WHERE serverId = :serverId",
        connectionType = POSTGRES)
    void deleteByServerId(@Define("table") String table, @Bind("serverId") String serverId);

    @ConnectionAwareSqlUpdate(
        value =
            "DELETE FROM mcp_execution_entity "
                + "WHERE id IN ("
                + "  SELECT id FROM ("
                + "    SELECT me.id FROM mcp_execution_entity me "
                + "    LEFT JOIN mcp_server_entity ms ON me.serverId = ms.id "
                + "    WHERE ms.id IS NULL "
                + "    LIMIT :limit"
                + "  ) sub"
                + ")",
        connectionType = MYSQL)
    @ConnectionAwareSqlUpdate(
        value =
            "DELETE FROM mcp_execution_entity "
                + "WHERE id IN ("
                + "  SELECT me.id FROM mcp_execution_entity me "
                + "  LEFT JOIN mcp_server_entity ms ON me.serverId = ms.id "
                + "  WHERE ms.id IS NULL "
                + "  LIMIT :limit"
                + ")",
        connectionType = POSTGRES)
    int deleteOrphanedRecords(@Bind("limit") int limit);
  }

  interface LLMServiceDAO extends EntityDAO<org.openmetadata.schema.entity.services.LLMService> {
    @Override
    default String getTableName() {
      return "llm_service_entity";
    }

    @Override
    default Class<org.openmetadata.schema.entity.services.LLMService> getEntityClass() {
      return org.openmetadata.schema.entity.services.LLMService.class;
    }
  }

  interface McpServiceDAO extends EntityDAO<org.openmetadata.schema.entity.services.McpService> {
    @Override
    default String getTableName() {
      return "mcp_service_entity";
    }

    @Override
    default Class<org.openmetadata.schema.entity.services.McpService> getEntityClass() {
      return org.openmetadata.schema.entity.services.McpService.class;
    }

    @Override
    default String getNameHashColumn() {
      return "nameHash";
    }
  }
}
