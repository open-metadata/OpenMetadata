/*
 *  Copyright 2026 Collate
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

package org.openmetadata.service.migration.utils.v212;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * Removes the {@code cascadeOwners} flag from every stored approval step, the workflows and their
 * version history, since the schema no longer has it and a stored definition that still carries it
 * cannot be read. A step with the flag on stores the {@code serviceAndDomainOwners} strategy in
 * its place, whatever strategy it was paired with, so it keeps asking the service's owners, then
 * the domains' owners
 * (ADR:2026-12-14-the-service-and-domain-owner-fallback-is-an-empty-assignee-strategy). Rows are
 * changed as trees; the server deploys a changed workflow when it starts
 * (ADR:2026-11-23-a-changed-workflow-is-deployed-when-the-server-starts).
 */
@Slf4j
public final class ServiceAndDomainOwnersStrategyMigration {
  public static final String STEP_NAME = "serviceAndDomainOwnersStrategy";
  private static final String NODES = "nodes";
  private static final String ID = "id";
  private static final String NAME = "name";
  private static final String JSON = "json";
  private static final String EXTENSION = "extension";
  private static final String CONFIG = "config";
  private static final String ASSIGNEES = "assignees";
  private static final String CASCADE_OWNERS = "cascadeOwners";
  private static final String EMPTY_ASSIGNEE_STRATEGY = "emptyAssigneeStrategy";
  private static final String SERVICE_AND_DOMAIN_OWNERS = "serviceAndDomainOwners";
  private static final String VERSION_PREFIX = "workflowDefinition.version.%";
  // One row per workflow definition; the text filter skips rows without the flag before parsing.
  private static final String SELECT_WORKFLOWS_MYSQL =
      "SELECT id, name, json FROM workflow_definition_entity WHERE json LIKE '%cascadeOwners%'";
  private static final String SELECT_WORKFLOWS_POSTGRES =
      "SELECT id, name, json FROM workflow_definition_entity "
          + "WHERE json::text LIKE '%cascadeOwners%'";
  private static final String SELECT_IDS = "SELECT id FROM workflow_definition_entity";
  // Looked up by id, the leading column of entity_extension's primary key, never scanned.
  private static final String SELECT_VERSIONS_MYSQL =
      "SELECT extension, json FROM entity_extension WHERE id = :id AND extension LIKE :prefix "
          + "AND json LIKE '%cascadeOwners%'";
  private static final String SELECT_VERSIONS_POSTGRES =
      "SELECT extension, json FROM entity_extension WHERE id = :id AND extension LIKE :prefix "
          + "AND json::text LIKE '%cascadeOwners%'";
  private static final String UPDATE_WORKFLOW_MYSQL =
      "UPDATE workflow_definition_entity SET json = :json WHERE id = :id";
  private static final String UPDATE_WORKFLOW_POSTGRES =
      "UPDATE workflow_definition_entity SET json = CAST(:json AS jsonb) WHERE id = :id";
  private static final String UPDATE_VERSION_MYSQL =
      "UPDATE entity_extension SET json = :json WHERE id = :id AND extension = :extension";
  private static final String UPDATE_VERSION_POSTGRES =
      "UPDATE entity_extension SET json = CAST(:json AS jsonb) "
          + "WHERE id = :id AND extension = :extension";

  private ServiceAndDomainOwnersStrategyMigration() {}

  public static void migrate(final Handle handle, final ConnectionType connectionType) {
    final boolean mysql = connectionType == ConnectionType.MYSQL;
    migrateWorkflows(handle, mysql);
    handle
        .createQuery(SELECT_IDS)
        .mapTo(String.class)
        .list()
        .forEach(id -> migrateVersions(handle, mysql, id));
  }

  private static void migrateWorkflows(final Handle handle, final boolean mysql) {
    final List<StoredRow> workflows =
        handle
            .createQuery(mysql ? SELECT_WORKFLOWS_MYSQL : SELECT_WORKFLOWS_POSTGRES)
            .map(
                (row, context) ->
                    new StoredRow(
                        row.getString(ID),
                        row.getString(NAME),
                        JsonUtils.readTree(row.getString(JSON))))
            .list();
    workflows.forEach(
        workflow -> {
          final ObjectNode updated = withoutCascadeOwners(workflow.json());
          if (!updated.equals(workflow.json())) {
            handle
                .createUpdate(mysql ? UPDATE_WORKFLOW_MYSQL : UPDATE_WORKFLOW_POSTGRES)
                .bind(JSON, JsonUtils.pojoToJson(updated))
                .bind(ID, workflow.id())
                .execute();
            LOG.info("[v212] {} no longer stores cascadeOwners", workflow.key());
          }
        });
  }

  private static void migrateVersions(final Handle handle, final boolean mysql, final String id) {
    final List<StoredRow> versions =
        handle
            .createQuery(mysql ? SELECT_VERSIONS_MYSQL : SELECT_VERSIONS_POSTGRES)
            .bind(ID, id)
            .bind("prefix", VERSION_PREFIX)
            .map(
                (row, context) ->
                    new StoredRow(
                        id, row.getString(EXTENSION), JsonUtils.readTree(row.getString(JSON))))
            .list();
    versions.forEach(
        version -> {
          final ObjectNode updated = withoutCascadeOwners(version.json());
          if (!updated.equals(version.json())) {
            handle
                .createUpdate(mysql ? UPDATE_VERSION_MYSQL : UPDATE_VERSION_POSTGRES)
                .bind(JSON, JsonUtils.pojoToJson(updated))
                .bind(ID, id)
                .bind(EXTENSION, version.key())
                .execute();
          }
        });
  }

  /** {@code stored} with no cascadeOwners; a step that had it on stores the strategy instead. */
  static ObjectNode withoutCascadeOwners(final JsonNode stored) {
    final ObjectNode workflow = stored.deepCopy();
    workflow
        .path(NODES)
        .forEach(
            node -> {
              final JsonNode assignees = node.path(CONFIG).path(ASSIGNEES);
              if (assignees.isObject() && assignees.has(CASCADE_OWNERS)) {
                final ObjectNode rewritten = (ObjectNode) assignees;
                if (rewritten.path(CASCADE_OWNERS).asBoolean(false)) {
                  rewritten.put(EMPTY_ASSIGNEE_STRATEGY, SERVICE_AND_DOMAIN_OWNERS);
                }
                rewritten.remove(CASCADE_OWNERS);
              }
            });
    return workflow;
  }

  private record StoredRow(String id, String key, JsonNode json) {}
}
