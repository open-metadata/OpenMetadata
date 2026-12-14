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
 * Stores the owner fallback that asks the service's owners, then the domains' owners, then the
 * admins as the {@code serviceAndDomainOwners} empty-assignee strategy, in place of the
 * {@code cascadeOwners} flag paired with {@code assignAdmins}
 * (ADR:2026-12-14-the-service-and-domain-owner-fallback-is-an-empty-assignee-strategy). Any other
 * pairing with the flag keeps it: the flag is still honoured, and rewriting it would change who
 * is asked. Rows are changed as trees; the server deploys a changed workflow when it starts
 * (ADR:2026-11-23-a-changed-workflow-is-deployed-when-the-server-starts).
 */
@Slf4j
public final class ServiceAndDomainOwnersStrategyMigration {
  public static final String STEP_NAME = "serviceAndDomainOwnersStrategy";
  private static final String NODES = "nodes";
  private static final String NAME = "name";
  private static final String JSON = "json";
  private static final String CONFIG = "config";
  private static final String ASSIGNEES = "assignees";
  private static final String CASCADE_OWNERS = "cascadeOwners";
  private static final String EMPTY_ASSIGNEE_STRATEGY = "emptyAssigneeStrategy";
  private static final String ASSIGN_ADMINS = "assignAdmins";
  private static final String SERVICE_AND_DOMAIN_OWNERS = "serviceAndDomainOwners";
  // The table holds one row per workflow definition; the text filter skips the rows without the
  // flag before any JSON is parsed.
  private static final String SELECT_MYSQL =
      "SELECT name, json FROM workflow_definition_entity WHERE json LIKE '%cascadeOwners%'";
  private static final String SELECT_POSTGRES =
      "SELECT name, json FROM workflow_definition_entity WHERE json::text LIKE '%cascadeOwners%'";
  private static final String UPDATE_MYSQL =
      "UPDATE workflow_definition_entity SET json = :json WHERE name = :name";
  private static final String UPDATE_POSTGRES =
      "UPDATE workflow_definition_entity SET json = CAST(:json AS jsonb) WHERE name = :name";

  private ServiceAndDomainOwnersStrategyMigration() {}

  public static void migrate(final Handle handle, final ConnectionType connectionType) {
    final List<StoredWorkflow> workflows =
        handle
            .createQuery(connectionType == ConnectionType.MYSQL ? SELECT_MYSQL : SELECT_POSTGRES)
            .map(
                (row, context) ->
                    new StoredWorkflow(
                        row.getString(NAME), JsonUtils.readTree(row.getString(JSON))))
            .list();
    workflows.forEach(workflow -> store(handle, connectionType, workflow));
  }

  private static void store(
      final Handle handle, final ConnectionType connectionType, final StoredWorkflow workflow) {
    final ObjectNode updated = withServiceAndDomainOwnersStrategy(workflow.json());
    if (!updated.equals(workflow.json())) {
      handle
          .createUpdate(connectionType == ConnectionType.MYSQL ? UPDATE_MYSQL : UPDATE_POSTGRES)
          .bind(JSON, JsonUtils.pojoToJson(updated))
          .bind(NAME, workflow.name())
          .execute();
      LOG.info(
          "[v212] {} stores its service and domain owner fallback as the {} strategy",
          workflow.name(),
          SERVICE_AND_DOMAIN_OWNERS);
    }
  }

  /** {@code stored} with every cascadeOwners and assignAdmins pair rewritten to the strategy. */
  static ObjectNode withServiceAndDomainOwnersStrategy(final JsonNode stored) {
    final ObjectNode workflow = stored.deepCopy();
    workflow
        .path(NODES)
        .forEach(
            node -> {
              final JsonNode assignees = node.path(CONFIG).path(ASSIGNEES);
              if (isCascadeToAdmins(assignees)) {
                final ObjectNode rewritten = (ObjectNode) assignees;
                rewritten.remove(CASCADE_OWNERS);
                rewritten.put(EMPTY_ASSIGNEE_STRATEGY, SERVICE_AND_DOMAIN_OWNERS);
              }
            });
    return workflow;
  }

  private static boolean isCascadeToAdmins(final JsonNode assignees) {
    return assignees.isObject()
        && assignees.path(CASCADE_OWNERS).asBoolean(false)
        && ASSIGN_ADMINS.equals(assignees.path(EMPTY_ASSIGNEE_STRATEGY).asText());
  }

  private record StoredWorkflow(String name, JsonNode json) {}
}
