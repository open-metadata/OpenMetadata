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

package org.openmetadata.service.migration.utils.v220;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * Adds the {@code ontologyShape} resource to the rules of the seeded ontology author and reviewer
 * policies on an installed catalog.
 *
 * <p>A seeded policy is created only when it is missing, so a policy created by an earlier release
 * never picks up a resource added to its seed. The step changes one rule of each policy, and only
 * when that rule exists and does not list the resource yet, so a second run changes nothing and an
 * administrator's other edits are left as they are. A policy that does not exist yet is not
 * created: seeding creates it with the new list.
 */
@Slf4j
public final class OntologyShapePolicyRules {

  /** Run once per version through {@code DataMigrationStep}. */
  public static final String STEP_NAME = "ontology-shape-policy-rules";

  static final String RESOURCE = "ontologyShape";

  /** Seeded policy name to the name of the rule that lists the ontology resources. */
  static final Map<String, String> RULES =
      Map.of(
          "OntologyAuthorPolicy", "OntologyAuthorPolicy-AuthorRule",
          "OntologyReviewerPolicy", "OntologyReviewerPolicy-ViewRule");

  private static final String POLICY_TABLE = "policy_entity";
  private static final String RULES_FIELD = "rules";
  private static final String NAME_FIELD = "name";
  private static final String RESOURCES_FIELD = "resources";
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private OntologyShapePolicyRules() {}

  public static void addShapeResource(final Handle handle, final ConnectionType connectionType) {
    RULES.forEach((policy, rule) -> addToRule(handle, connectionType, policy, rule));
  }

  private static void addToRule(
      final Handle handle,
      final ConnectionType connectionType,
      final String policyName,
      final String ruleName) {
    final List<Map<String, Object>> rows =
        handle
            .createQuery("SELECT id, json FROM " + POLICY_TABLE + " WHERE name = :name")
            .bind("name", policyName)
            .mapToMap()
            .list();
    for (final Map<String, Object> row : rows) {
      final JsonNode policy = parse(row.get("json"));
      if (policy instanceof ObjectNode && listResource((ObjectNode) policy, ruleName)) {
        store(handle, connectionType, String.valueOf(row.get("id")), policy);
        LOG.info("Added {} to rule {} of {}", RESOURCE, ruleName, policyName);
      }
    }
  }

  /** Returns true when the rule exists, lists its resources and the resource was added to them. */
  private static boolean listResource(final ObjectNode policy, final String ruleName) {
    final JsonNode rules = policy.get(RULES_FIELD);
    if (rules == null || !rules.isArray()) {
      return false;
    }
    for (final JsonNode rule : rules) {
      if (ruleName.equals(rule.path(NAME_FIELD).asText()) && rule.get(RESOURCES_FIELD) != null) {
        return append(rule.get(RESOURCES_FIELD));
      }
    }
    return false;
  }

  private static boolean append(final JsonNode resources) {
    if (!resources.isArray() || contains(resources)) {
      return false;
    }
    ((ArrayNode) resources).add(RESOURCE);
    return true;
  }

  private static boolean contains(final JsonNode resources) {
    for (final JsonNode resource : resources) {
      if (RESOURCE.equals(resource.asText())) {
        return true;
      }
    }
    return false;
  }

  private static JsonNode parse(final Object json) {
    try {
      return MAPPER.readTree(String.valueOf(json));
    } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
      throw new IllegalStateException("A stored policy is not valid JSON", exception);
    }
  }

  private static void store(
      final Handle handle,
      final ConnectionType connectionType,
      final String id,
      final JsonNode policy) {
    final String sql =
        switch (connectionType) {
          case MYSQL -> "UPDATE " + POLICY_TABLE + " SET json = :json WHERE id = :id";
          case POSTGRES -> "UPDATE "
              + POLICY_TABLE
              + " SET json = CAST(:json AS jsonb) WHERE id = :id";
        };
    handle.createUpdate(sql).bind("json", policy.toString()).bind("id", id).execute();
  }
}
