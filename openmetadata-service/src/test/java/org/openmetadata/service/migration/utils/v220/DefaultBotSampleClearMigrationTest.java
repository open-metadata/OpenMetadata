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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openmetadata.schema.entity.policies.Policy;
import org.openmetadata.schema.entity.policies.accessControl.Rule;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.jdbi3.PolicyRepository;

class DefaultBotSampleClearMigrationTest {
  @ParameterizedTest
  @ValueSource(strings = {"IngestionBotPolicy", "QualityBotPolicy"})
  void upgradesFrozenStockAndPreservesEveryOtherField(String name) throws IOException {
    ObjectNode policy = frozen(name);
    policy.put("id", "00000000-0000-0000-0000-000000000001");
    policy.put("updatedAt", 1234).put("updatedBy", "admin").put("version", 0.1);
    ObjectNode expected = policy.deepCopy();
    ((ArrayNode) expected.path("rules")).add(grant());
    assertTrue(DefaultBotSampleClearMigration.addSampleClearGrant(policy));
    assertEquals(expected, policy);
    try (var seed = getClass().getResourceAsStream("/json/data/policy/" + name + ".json")) {
      assertTrue(seed != null);
      ObjectNode fresh =
          (ObjectNode) JsonUtils.readTree(new String(seed.readAllBytes(), StandardCharsets.UTF_8));
      assertEquals(expected.path("rules"), fresh.path("rules"));
    }
    assertFalse(DefaultBotSampleClearMigration.addSampleClearGrant(policy));
    assertEquals(expected, policy);
  }

  @Test
  void upgradesHistoricalIngestionDefaultWithoutAddingBulkOperations() throws IOException {
    ObjectNode policy = frozen("PreBulkIngestionBotPolicy");
    ObjectNode expected = policy.deepCopy();
    ((ArrayNode) expected.path("rules")).add(grant());
    assertTrue(DefaultBotSampleClearMigration.addSampleClearGrant(policy));
    assertEquals(expected, policy);
    assertFalse(DefaultBotSampleClearMigration.addSampleClearGrant(policy));
    assertEquals(expected, policy);
  }

  @ParameterizedTest
  @ValueSource(strings = {"BulkCreate", "BulkUpdate"})
  void preservesPartiallyChangedBulkOperations(String operation) throws IOException {
    ObjectNode policy = frozen("PreBulkIngestionBotPolicy");
    ((ArrayNode) policy.path("rules").get(0).path("operations")).add(operation);
    ObjectNode before = policy.deepCopy();
    assertFalse(DefaultBotSampleClearMigration.addSampleClearGrant(policy));
    assertEquals(before, policy);
  }

  @ParameterizedTest
  @ValueSource(strings = {"IngestionBotPolicy", "QualityBotPolicy", "PreBulkIngestionBotPolicy"})
  void acceptsRepositorySortedSerializedDefaults(String name) throws IOException {
    Policy policy = JsonUtils.readValue(frozen(name).toString(), Policy.class);
    for (Rule rule : policy.getRules()) {
      rule.setResources(PolicyRepository.filterRedundantResources(rule.getResources()));
      rule.setOperations(PolicyRepository.filterRedundantOperations(rule.getOperations()));
      rule.getOperations().sort(Comparator.comparing(MetadataOperation::value));
    }
    policy.getRules().sort(Comparator.comparing(Rule::getName));
    ObjectNode stored = (ObjectNode) JsonUtils.readTree(JsonUtils.pojoToJson(policy));
    assertTrue(DefaultBotSampleClearMigration.addSampleClearGrant(stored));
    assertEquals(3, stored.path("rules").size());
  }

  @ParameterizedTest
  @ValueSource(strings = {"IngestionBotPolicy", "QualityBotPolicy", "PreBulkIngestionBotPolicy"})
  void preservesCustomDisabledDeletedAndNonSystemPolicies(String name) throws IOException {
    List<Consumer<ObjectNode>> changes =
        List.of(
            p -> p.put("enabled", false),
            p -> p.putNull("enabled"),
            p -> p.putNull("disabled"),
            p -> p.putNull("deleted"),
            p -> p.put("disabled", true),
            p -> p.put("deleted", true),
            p -> p.put("provider", "user"),
            p -> p.put("displayName", "Customized"),
            p -> p.put("allowDelete", true),
            p -> p.put("allowEdit", false),
            p -> p.set("owners", JsonUtils.readTree("[{\"id\":\"owner\"}]")),
            p -> p.put("name", "OtherPolicy"),
            p -> ((ObjectNode) p.path("rules").get(0)).put("condition", "isOwner()"),
            p -> ((ObjectNode) p.path("rules").get(0)).put("effect", "deny"),
            p -> ((ObjectNode) p.path("rules").get(0)).put("description", "Custom rule"),
            p ->
                ((ObjectNode) p.path("rules").get(0))
                    .set("resources", JsonUtils.readTree("[\"table\"]")),
            p ->
                ((ObjectNode) p.path("rules").get(0))
                    .set("operations", JsonUtils.readTree("[\"ViewAll\"]")),
            p -> ((ArrayNode) p.path("rules")).add(grant().put("effect", "deny")),
            p -> p.remove("rules"));
    for (Consumer<ObjectNode> change : changes) {
      ObjectNode policy = frozen(name);
      change.accept(policy);
      ObjectNode before = policy.deepCopy();
      assertFalse(DefaultBotSampleClearMigration.addSampleClearGrant(policy), before.toString());
      assertEquals(before, policy);
    }
  }

  private static ObjectNode grant() {
    return (ObjectNode)
        JsonUtils.readTree(
            """
        {"name":"DeleteTestCaseFailedRowsSample-Allow",
         "description":"Allow bots to clear failed rows samples for test cases",
         "resources":["testCase"],"operations":["DeleteTestCaseFailedRowsSample"],"effect":"allow"}
        """);
  }

  private static ObjectNode frozen(String name) throws IOException {
    try (var stream =
        DefaultBotSampleClearMigrationTest.class.getResourceAsStream(
            "/migration/v220/default-bot-policies/" + name + ".json")) {
      if (stream == null) {
        throw new IOException("Missing frozen policy " + name);
      }
      return (ObjectNode)
          JsonUtils.readTree(new String(stream.readAllBytes(), StandardCharsets.UTF_8));
    }
  }
}
