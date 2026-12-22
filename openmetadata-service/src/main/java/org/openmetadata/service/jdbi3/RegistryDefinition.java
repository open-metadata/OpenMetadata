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

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;

/**
 * The part of a registry asset that its reviewers approve: what it runs and which data it reaches.
 * Catalog metadata, metrics and governance assessments are written after an approval as a matter of
 * course, so they stay out of it. Skills compare their whole package instead.
 *
 * <p>ADR:2026-12-21-changing-an-approved-ai-asset-returns-it-to-draft
 */
final class RegistryDefinition {
  static final Map<String, List<String>> POINTERS =
      Map.of(
          Entity.AI_APPLICATION,
          List.of(
              "/applicationType",
              "/framework",
              "/primaryModel",
              "/modelConfigurations",
              "/promptTemplates",
              "/mcpServers",
              "/tools",
              "/dataSources",
              "/knowledgeBases",
              "/upstreamApplications",
              "/downstreamApplications",
              "/sourceCode",
              "/deploymentUrl",
              "/governanceMetadata/dataClassification"),
          Entity.LLM_MODEL,
          List.of(
              "/baseModel",
              "/modelType",
              "/modelProvider",
              "/providerModelId",
              "/modelVersion",
              "/capabilities",
              "/modelSpecifications",
              "/deploymentInfo"),
          Entity.MCP_SERVER,
          List.of(
              "/serverType",
              "/transportType",
              "/protocolVersion",
              "/connectionConfig",
              "/capabilities",
              "/tools",
              "/resources",
              "/prompts",
              "/sourceCode",
              "/deploymentUrl",
              "/governanceMetadata/dataClassification"),
          Entity.PROMPT_TEMPLATE,
          List.of(
              "/templateContent",
              "/systemPrompt",
              "/variables",
              "/examples",
              "/templateType",
              "/templateVersion"));

  private static final Set<String> REFERENCES =
      Set.of(
          "/primaryModel",
          "/modelConfigurations/model",
          "/promptTemplates",
          "/mcpServers",
          "/tools",
          "/dataSources",
          "/knowledgeBases",
          "/upstreamApplications",
          "/downstreamApplications",
          "/resources/sourceEntity");

  private static final Set<String> FREE_FORM =
      Set.of(
          "/tools/inputSchema",
          "/tools/outputSchema",
          "/connectionConfig/env",
          "/prompts/examples/arguments",
          "/examples/variables");

  private RegistryDefinition() {}

  /** Whether an edit replaces an approved definition without itself moving the asset's stage. */
  static boolean outdatesApproval(
      String entityType, EntityInterface<?> original, EntityInterface<?> updated) {
    return original.getEntityStatus() == EntityStatus.APPROVED
        && updated.getEntityStatus() == EntityStatus.APPROVED
        && !of(entityType, original).equals(of(entityType, updated));
  }

  private static ObjectNode of(String entityType, EntityInterface<?> asset) {
    final JsonNode document = JsonUtils.valueToTree(asset);
    final ObjectNode definition = JsonNodeFactory.instance.objectNode();
    for (String pointer : POINTERS.get(entityType)) {
      final JsonNode value = comparable(pointer, document.at(pointer));
      if (!isBlank(value)) {
        definition.set(pointer, value);
      }
    }
    return definition;
  }

  /**
   * Absent, null and empty values are equal, and a reference is its target's id. A tool's schemas
   * and a server's environment hold keys their author chose, so they are compared as they are.
   */
  private static JsonNode comparable(String path, JsonNode value) {
    final JsonNode result;
    if (FREE_FORM.contains(path)) {
      result = value;
    } else if (REFERENCES.contains(path) && value.hasNonNull("id")) {
      // The rest of a reference is a copy of its target, which a rename there also changes.
      result = value.get("id");
    } else if (value.isObject()) {
      final ObjectNode fields = JsonNodeFactory.instance.objectNode();
      value
          .properties()
          .forEach(
              field -> {
                final JsonNode child = comparable(path + "/" + field.getKey(), field.getValue());
                if (!isBlank(child)) {
                  fields.set(field.getKey(), child);
                }
              });
      result = fields;
    } else if (value.isArray()) {
      final ArrayNode items = JsonNodeFactory.instance.arrayNode();
      value.forEach(item -> items.add(comparable(path, item)));
      result = items;
    } else {
      result = value;
    }
    return result;
  }

  private static boolean isBlank(JsonNode value) {
    return value.isMissingNode() || value.isNull() || (value.isContainerNode() && value.isEmpty());
  }
}
