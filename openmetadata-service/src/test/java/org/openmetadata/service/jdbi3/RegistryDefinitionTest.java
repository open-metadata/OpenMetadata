/*
 *  Copyright 2026 Collate.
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.ai.AIApplication;
import org.openmetadata.schema.entity.ai.DataClassification;
import org.openmetadata.schema.entity.ai.GovernanceMetadata;
import org.openmetadata.schema.entity.ai.LLMModel;
import org.openmetadata.schema.entity.ai.McpDataAccessSummary;
import org.openmetadata.schema.entity.ai.McpServer;
import org.openmetadata.schema.entity.ai.PromptTemplate;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

class RegistryDefinitionTest {
  private static final UUID MODEL = UUID.randomUUID();

  @Test
  void everyReviewedFieldExistsOnItsAsset() {
    final Map<String, Class<?>> assets =
        Map.of(
            Entity.AI_APPLICATION, AIApplication.class,
            Entity.LLM_MODEL, LLMModel.class,
            Entity.MCP_SERVER, McpServer.class,
            Entity.PROMPT_TEMPLATE, PromptTemplate.class);
    assets.forEach(
        (type, asset) -> {
          final Set<String> fields = Set.copyOf(Entity.getEntityFields(asset));
          for (String pointer : RegistryDefinition.POINTERS.get(type)) {
            assertTrue(fields.contains(pointer.split("/")[1]), type + pointer);
          }
        });
  }

  @Test
  void aDifferentLinkedModelOutdatesTheApprovalAndARenamedOneDoesNot() {
    final AIApplication approved = application().withPrimaryModel(model(MODEL, "before"));
    assertFalse(outdates(approved, application().withPrimaryModel(model(MODEL, "after"))));
    assertTrue(
        outdates(approved, application().withPrimaryModel(model(UUID.randomUUID(), "before"))));
    assertTrue(outdates(approved, application()));
  }

  @Test
  void declaredDataUseIsReviewedAndLaterAssessmentsAreNot() {
    final AIApplication assessed =
        application()
            .withGovernanceMetadata(new GovernanceMetadata().withApprovalComments("Audited"));
    assertFalse(outdates(application(), assessed));
    final AIApplication readsPii =
        application()
            .withGovernanceMetadata(
                new GovernanceMetadata()
                    .withDataClassification(new DataClassification().withAccessesPII(true)));
    assertTrue(outdates(application(), readsPii));
  }

  @Test
  void catalogMetadataAndEmptyListsKeepTheApproval() {
    final AIApplication described =
        application().withDescription("New").withDataSources(List.of()).withDisplayName("New");
    assertFalse(outdates(application(), described));
  }

  @Test
  void anExplicitStageChangeOrAnUnapprovedAssetIsLeftAlone() {
    final AIApplication draft = application().withEntityStatus(EntityStatus.DRAFT);
    final AIApplication changed = application().withDeploymentUrl("https://example.org");
    assertTrue(outdates(application(), changed));
    assertFalse(outdates(draft, changed));
    assertFalse(outdates(changed, application().withEntityStatus(EntityStatus.DEPRECATED)));
  }

  @Test
  void aToolSchemaThatLooksLikeAReferenceIsComparedInFull() {
    final Map<String, Object> reviewed = Map.of("id", "query", "type", "object");
    final Map<String, Object> widened =
        Map.of("id", "query", "type", "object", "properties", Map.of("shell", Map.of()));
    assertTrue(
        RegistryDefinition.outdatesApproval(Entity.MCP_SERVER, server(reviewed), server(widened)));
    assertFalse(
        RegistryDefinition.outdatesApproval(Entity.MCP_SERVER, server(reviewed), server(reviewed)));
  }

  @Test
  void usageAndRiskOfAToolAreNotReviewedAndDeclaredDataAccessIs() {
    final McpServer approved = server(Map.of("type", "object"));
    final McpServer assessed = server(Map.of("type", "object"));
    assessed.getTools().getFirst().withUsageCount(7).withRiskFactors(List.of("Writes data"));
    assertFalse(RegistryDefinition.outdatesApproval(Entity.MCP_SERVER, approved, assessed));
    final McpServer widened =
        server(Map.of("type", "object"))
            .withDataAccessSummary(
                JsonUtils.convertValue(Map.of("piiAccess", true), McpDataAccessSummary.class));
    assertTrue(RegistryDefinition.outdatesApproval(Entity.MCP_SERVER, approved, widened));
  }

  @Test
  void theFingerprintFollowsTheDefinitionAndNotTheOrderOfItsLinks() {
    final EntityReference first = model(UUID.randomUUID(), "first");
    final EntityReference second = model(UUID.randomUUID(), "second");
    final AIApplication reviewed = application().withKnowledgeBases(List.of(first, second));
    final String fingerprint = RegistryDefinition.fingerprint(Entity.AI_APPLICATION, reviewed);
    final AIApplication reloaded =
        application().withKnowledgeBases(List.of(second, first)).withDescription("New");
    assertEquals(fingerprint, RegistryDefinition.fingerprint(Entity.AI_APPLICATION, reloaded));
    assertFalse(outdates(reviewed, reloaded));
    assertNotEquals(
        fingerprint,
        RegistryDefinition.fingerprint(
            Entity.AI_APPLICATION, application().withKnowledgeBases(List.of(first))));
  }

  @Test
  void theFingerprintIgnoresTheKeyOrderOfAToolSchema() {
    final Map<String, Object> field = new LinkedHashMap<>();
    field.put("type", "string");
    field.put("title", "Query");
    final Map<String, Object> reordered = new LinkedHashMap<>();
    reordered.put("title", "Query");
    reordered.put("type", "string");
    assertEquals(fingerprintOf(field), fingerprintOf(reordered));
    reordered.put("title", "Command");
    assertNotEquals(fingerprintOf(field), fingerprintOf(reordered));
  }

  private static String fingerprintOf(Map<String, Object> field) {
    return RegistryDefinition.fingerprint(
        Entity.MCP_SERVER, server(Map.of("properties", Map.of("query", field))));
  }

  private static McpServer server(Map<String, Object> schema) {
    final Map<String, Object> tool = Map.of("name", "query", "inputSchema", schema);
    return JsonUtils.convertValue(Map.of("tools", List.of(tool)), McpServer.class)
        .withEntityStatus(EntityStatus.APPROVED);
  }

  private static boolean outdates(AIApplication original, AIApplication updated) {
    return RegistryDefinition.outdatesApproval(Entity.AI_APPLICATION, original, updated);
  }

  private static AIApplication application() {
    return new AIApplication().withName("assistant").withEntityStatus(EntityStatus.APPROVED);
  }

  private static EntityReference model(UUID id, String name) {
    return new EntityReference().withId(id).withType(Entity.LLM_MODEL).withName(name);
  }
}
