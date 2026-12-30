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
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.StreamSupport;
import org.apache.commons.codec.digest.DigestUtils;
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
public final class RegistryDefinition {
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
              "/dataAccessSummary",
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
          "/resources/sourceEntity",
          "/dataAccessSummary/dataSources");

  /** Usage counters, catalog tags and risk assessments kept inside a reviewed list. */
  private static final Set<String> NOT_REVIEWED =
      Set.of(
          "/tools/usageCount",
          "/tools/lastUsedAt",
          "/tools/tags",
          "/tools/riskLevel",
          "/tools/riskFactors",
          "/resources/size",
          "/resources/lastModified",
          "/resources/accessCount",
          "/resources/tags",
          "/prompts/usageCount",
          "/prompts/lastUsedAt",
          "/prompts/tags");

  private static final Set<String> FREE_FORM =
      Set.of(
          "/tools/inputSchema",
          "/tools/outputSchema",
          "/connectionConfig/env",
          "/prompts/examples/arguments",
          "/examples/variables");

  private RegistryDefinition() {}

  /** Identifies the definition a reviewer was asked to decide on, without copying its content. */
  public static String fingerprint(String entityType, EntityInterface<?> asset) {
    return DigestUtils.sha256Hex(sortedByKey(of(entityType, asset)).toString());
  }

  /** Comparing two definitions ignores the order of their keys, so their hashes must as well. */
  private static JsonNode sortedByKey(JsonNode value) {
    JsonNode result = value;
    if (value.isObject()) {
      final ObjectNode fields = JsonNodeFactory.instance.objectNode();
      value.properties().stream()
          .sorted(Map.Entry.comparingByKey())
          .forEach(field -> fields.set(field.getKey(), sortedByKey(field.getValue())));
      result = fields;
    } else if (value.isArray()) {
      final ArrayNode items = JsonNodeFactory.instance.arrayNode();
      value.forEach(item -> items.add(sortedByKey(item)));
      result = items;
    }
    return result;
  }

  /** Whether an edit replaces an approved definition without itself moving the asset's stage. */
  static boolean outdatesApproval(
      String entityType, EntityInterface<?> original, EntityInterface<?> updated) {
    return original.getEntityStatus() == EntityStatus.APPROVED
        && updated.getEntityStatus() == EntityStatus.APPROVED
        && !of(entityType, original).equals(of(entityType, updated));
  }

  /**
   * Gives a PUT back the reviewed fields it omits. A connector that could not reach its server, or
   * that never sends a field a person filled in, must not erase the definition that was approved.
   */
  static void keepOmitted(
      String entityType, EntityInterface<?> original, EntityInterface<?> updated) {
    final JsonNode stored = JsonUtils.valueToTree(original);
    final JsonNode sent = JsonUtils.valueToTree(updated);
    final ObjectNode kept = JsonNodeFactory.instance.objectNode();
    for (String pointer : POINTERS.get(entityType)) {
      final String[] path = pointer.substring(1).split("/");
      final JsonNode parent = sent.path(path[0]);
      if (isAbsent(parent) && stored.hasNonNull(path[0])) {
        kept.set(path[0], stored.get(path[0]));
      } else if (parent.isObject() && isAbsent(sent.at(pointer)) && !isAbsent(stored.at(pointer))) {
        kept.set(path[0], ((ObjectNode) parent).set(path[1], stored.at(pointer)));
      }
    }
    if (!kept.isEmpty()) {
      JsonUtils.overwriteFromTokenBuffer(updated, JsonUtils.toTokenBuffer(kept));
    }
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
                if (!isBlank(child) && !NOT_REVIEWED.contains(path + "/" + field.getKey())) {
                  fields.set(field.getKey(), child);
                }
              });
      result = fields;
    } else if (value.isArray()) {
      final ArrayNode items = JsonNodeFactory.instance.arrayNode();
      final var compared =
          StreamSupport.stream(value.spliterator(), false).map(item -> comparable(path, item));
      // Links are stored as relationships, which are read back in no fixed order.
      (REFERENCES.contains(path)
              ? compared.sorted(Comparator.comparing(JsonNode::toString))
              : compared)
          .forEach(items::add);
      result = items;
    } else {
      result = value;
    }
    return result;
  }

  private static boolean isAbsent(JsonNode value) {
    return value.isMissingNode() || value.isNull();
  }

  private static boolean isBlank(JsonNode value) {
    return isAbsent(value) || (value.isContainerNode() && value.isEmpty());
  }
}
