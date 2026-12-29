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

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.StreamSupport;
import lombok.extern.slf4j.Slf4j;
import org.jdbi.v3.core.Handle;
import org.openmetadata.service.jdbi3.locator.ConnectionType;

/**
 * Lets the holders of three seeded policies comment and suggest changes on an installed catalog.
 *
 * <p>A seeded policy is created only when it is missing, so one created by an earlier release never
 * picks up a rule added to its seed. A policy that already says something about commenting or
 * suggesting is left alone, so a second run changes nothing and an administrator's own rule stays.
 */
@Slf4j
public final class CollaborationPolicyRules {

  /** Run once per version through {@code DataMigrationStep}. */
  public static final String STEP_NAME = "collaboration-policy-rules";

  private static final String GROUP = "CollaborateAll";

  /** As a policy is stored: its repository turns the "all" of a seed into this. */
  private static final String ALL_RESOURCES = "All";

  private static final Set<String> OPERATIONS = Set.of(GROUP, "Comment", "Suggest");

  /** Seeded policy name to the name of the rule its seed has for this. */
  private static final Map<String, String> RULES =
      Map.of(
          "DataConsumerPolicy", "DataConsumerPolicy-Collaborate-Rule",
          "DataStewardPolicy", "DataStewardPolicy-Collaborate-Rule",
          "ApplicationBotPolicy", "ApplicationBotRule-Collaborate");

  private static final String DESCRIPTION =
      "Allow comments, replies and suggested changes on what a user can view. CollaborateAll covers"
          + " Comment and Suggest. To allow only one of the two, list it instead.";
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private CollaborationPolicyRules() {}

  public static void migrate(Handle handle, ConnectionType connectionType) {
    RULES.forEach((policy, rule) -> addRule(handle, connectionType, policy, rule));
  }

  private static void addRule(
      Handle handle, ConnectionType connectionType, String policyName, String ruleName) {
    List<Map<String, Object>> rows =
        handle
            .createQuery("SELECT id, json FROM policy_entity WHERE name = :name")
            .bind("name", policyName)
            .mapToMap()
            .list();
    for (Map<String, Object> row : rows) {
      JsonNode policy = parse(row.get("json"));
      if (policy.get("rules") instanceof ArrayNode rules && !decidesOnCollaboration(rules)) {
        rules.add(rule(ruleName));
        store(handle, connectionType, String.valueOf(row.get("id")), policy);
        LOG.info("Added rule {} to {}", ruleName, policyName);
      }
    }
  }

  private static boolean decidesOnCollaboration(ArrayNode rules) {
    return StreamSupport.stream(rules.spliterator(), false)
        .flatMap(rule -> StreamSupport.stream(rule.path("operations").spliterator(), false))
        .anyMatch(operation -> OPERATIONS.contains(operation.asText()));
  }

  private static ObjectNode rule(String name) {
    ObjectNode rule =
        MAPPER
            .createObjectNode()
            .put("name", name)
            .put("description", DESCRIPTION)
            .put("effect", "allow");
    rule.putArray("operations").add(GROUP);
    rule.putArray("resources").add(ALL_RESOURCES);
    return rule;
  }

  private static JsonNode parse(Object json) {
    try {
      return MAPPER.readTree(String.valueOf(json));
    } catch (JsonProcessingException exception) {
      throw new IllegalStateException("A stored policy is not valid JSON", exception);
    }
  }

  private static void store(
      Handle handle, ConnectionType connectionType, String id, JsonNode policy) {
    String json =
        switch (connectionType) {
          case MYSQL -> ":json";
          case POSTGRES -> "CAST(:json AS jsonb)";
        };
    handle
        .createUpdate("UPDATE policy_entity SET json = " + json + " WHERE id = :id")
        .bind("json", policy.toString())
        .bind("id", id)
        .execute();
  }
}
