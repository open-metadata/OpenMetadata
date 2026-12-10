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
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jdbi.v3.core.Handle;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/** Adds the sample-clear grant only to unchanged installed default bot policies. */
public final class DefaultBotSampleClearMigration {
  public static final String STEP_NAME = "grantDefaultBotsFailedRowsSampleDelete";
  private static final String NAME = "name";
  private static final String RULES = "rules";
  private static final String ENABLED = "enabled";
  private static final String DELETED = "deleted";
  private static final String DISABLED = "disabled";
  private static final List<String> GENERATED_FIELDS =
      List.of(
          "id",
          "href",
          "version",
          "updatedAt",
          "updatedBy",
          "impersonatedBy",
          "changeDescription",
          "incrementalChangeDescription");
  private static final List<String> NULLABLE_OPTIONAL_FIELDS =
      List.of(
          "owners",
          "location",
          "teams",
          "roles",
          "domains",
          "allowEdit",
          "condition",
          "fullyQualifiedName");
  private static final JsonNode GRANT =
      JsonUtils.readTree(
          """
{
  "name": "DeleteTestCaseFailedRowsSample-Allow",
  "description": "Allow bots to clear failed rows samples for test cases",
  "resources": [
    "testCase"
  ],
  "operations": [
    "DeleteTestCaseFailedRowsSample"
  ],
  "effect": "allow"
}
      """);
  // Frozen before-change defaults keep this upgrade independent of future seed edits.
  private static final List<JsonNode> ORIGINAL_DEFAULTS =
      List.of(
          JsonUtils.readTree(
              """
{
  "name": "IngestionBotPolicy",
  "displayName": "Ingestion Bot Policy",
  "fullyQualifiedName": "IngestionBotPolicy",
  "description": "Policy for ingestion Bots to perform operations on metadata entities.",
  "enabled": true,
  "allowDelete": false,
  "provider": "system",
  "rules": [
    {
      "name": "IngestionBotRule-Allow",
      "description" : "Allow ingestion bots to create/update/delete data entities",
      "resources" : ["All"],
      "operations": ["Create", "BulkCreate", "BulkUpdate", "EditAll", "ViewAll", "Delete", "Trigger"],
      "effect": "allow"
    },
    {
      "name": "DisplayName-Deny",
      "description" : "Deny bots to update display name",
      "resources" : ["All"],
      "operations": ["EditDisplayName"],
      "effect": "deny"
    }
  ]
}
          """),
          JsonUtils.readTree(
              """
{
  "name": "QualityBotPolicy",
  "displayName": "Quality Bot Policy",
  "fullyQualifiedName": "QualityBotPolicy",
  "description": "Policy for Data Quality Bot to perform operations on metadata entities.",
  "enabled": true,
  "allowDelete": false,
  "provider": "system",
  "rules": [
    {
      "name": "QualityBotBotRule-Allow",
      "description" : "Allow updating sample data, profile data, and tests for all the resources.",
      "resources" : ["All"],
      "operations": ["EditAll", "ViewAll", "Trigger"],
      "effect": "allow"
    },
    {
      "name": "DisplayName-Deny",
      "description" : "Deny bots to update display name",
      "resources" : ["All"],
      "operations": ["EditDisplayName"],
      "effect": "deny"
    }
  ]
}
          """));

  private static final ObjectNode PRE_BULK_INGESTION_DEFAULT = preBulkIngestionDefault();

  private DefaultBotSampleClearMigration() {}

  private static ObjectNode preBulkIngestionDefault() {
    final ObjectNode policy = ((ObjectNode) ORIGINAL_DEFAULTS.getFirst()).deepCopy();
    final ObjectNode rule = (ObjectNode) policy.path(RULES).get(0);
    // Bulk operations were added only to the 1.11 seed; later upgrades added Trigger.
    rule.set(
        "operations",
        JsonUtils.readTree("[\"Create\",\"EditAll\",\"ViewAll\",\"Delete\",\"Trigger\"]"));
    return policy;
  }

  public static void migrate(final Handle handle, final ConnectionType connectionType) {
    handle.useTransaction(
        transaction -> {
          for (JsonNode original : ORIGINAL_DEFAULTS) {
            migratePolicy(transaction, connectionType, original.path(NAME).asText());
          }
        });
  }

  private static void migratePolicy(
      final Handle handle, final ConnectionType connectionType, final String name) {
    final Optional<PolicyRow> stored =
        handle
            .createQuery("SELECT id, json FROM policy_entity WHERE name = :name FOR UPDATE")
            .bind(NAME, name)
            .map((row, context) -> new PolicyRow(row.getString("id"), row.getString("json")))
            .findOne();
    if (stored.isPresent()
        && JsonUtils.readTree(stored.get().json()) instanceof ObjectNode policy
        && !hasCustomAttributes(handle, stored.get().id())
        && addSampleClearGrant(policy)) {
      writePolicy(handle, connectionType, stored.get().id(), policy);
    }
  }

  private static boolean hasCustomAttributes(final Handle handle, final String id) {
    return handle
        .createQuery(
            """
        SELECT 1 FROM entity_relationship
        WHERE toId = :id AND toEntity = 'policy' AND deleted = FALSE
          AND (relation = :owns OR (fromEntity = 'domain' AND relation = :has))
        LIMIT 1
        """)
        .bind("id", id)
        .bind("owns", Relationship.OWNS.ordinal())
        .bind("has", Relationship.HAS.ordinal())
        .mapTo(Integer.class)
        .findOne()
        .isPresent();
  }

  private static void writePolicy(
      final Handle handle,
      final ConnectionType connectionType,
      final String id,
      final ObjectNode policy) {
    final String jsonBind =
        connectionType == ConnectionType.MYSQL ? ":json" : "CAST(:json AS JSONB)";
    handle
        .createUpdate("UPDATE policy_entity SET json = " + jsonBind + " WHERE id = :id")
        .bind("id", id)
        .bind("json", policy.toString())
        .execute();
  }

  static boolean addSampleClearGrant(final ObjectNode policy) {
    final ObjectNode candidate = normalized(policy);
    final boolean stock =
        ORIGINAL_DEFAULTS.stream()
                .anyMatch(original -> candidate.equals(normalized((ObjectNode) original)))
            || candidate.equals(normalized(PRE_BULK_INGESTION_DEFAULT));
    if (stock) {
      ((ArrayNode) policy.path(RULES)).add(GRANT.deepCopy());
    }
    return stock;
  }

  private static ObjectNode normalized(final ObjectNode policy) {
    final ObjectNode normalized = policy.deepCopy();
    normalized.remove(GENERATED_FIELDS);
    removeNullFields(normalized);
    if (!normalized.has(ENABLED)) {
      normalized.put(ENABLED, true);
    }
    if (!normalized.has(DELETED)) {
      normalized.put(DELETED, false);
    }
    if (!normalized.has(DISABLED)) {
      normalized.put(DISABLED, false);
    }
    if (normalized.path(RULES) instanceof ArrayNode rules) {
      rules.forEach(DefaultBotSampleClearMigration::normalizeRule);
      sortArray(normalized, RULES);
    }
    return normalized;
  }

  private static void normalizeRule(final JsonNode rule) {
    if (rule instanceof ObjectNode object) {
      removeNullFields(object);
      sortArray(object, "resources");
      sortArray(object, "operations");
    }
  }

  private static void removeNullFields(final ObjectNode object) {
    final List<String> nullFields =
        object
            .propertyStream()
            .filter(field -> field.getValue().isNull())
            .filter(field -> NULLABLE_OPTIONAL_FIELDS.contains(field.getKey()))
            .map(Map.Entry::getKey)
            .toList();
    object.remove(nullFields);
  }

  private static void sortArray(final ObjectNode object, final String field) {
    if (object.path(field) instanceof ArrayNode array) {
      final List<JsonNode> sorted =
          array.valueStream().sorted(Comparator.comparing(JsonNode::toString)).toList();
      array.removeAll().addAll(sorted);
    }
  }

  private record PolicyRow(String id, String json) {}
}
