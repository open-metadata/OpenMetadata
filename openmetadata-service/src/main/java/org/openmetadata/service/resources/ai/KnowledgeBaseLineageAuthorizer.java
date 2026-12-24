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

package org.openmetadata.service.resources.ai;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.Entity.AI_APPLICATION;

import jakarta.json.JsonPatch;
import jakarta.ws.rs.core.SecurityContext;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.openmetadata.schema.entity.ai.AIApplication;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.policyevaluator.CreateResourceContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.ResourceContextInterface;
import org.openmetadata.service.util.JsonPatchUtils;

/**
 * The server keeps a lineage edge from every knowledge base an AI application lists, so changing
 * the list writes lineage. Any change needs EditLineage on the application, and each knowledge base
 * it adds needs EditLineage too, as {@code PUT} and {@code DELETE /v1/lineage} need on an edge's
 * ends. Taking one off the list needs nothing on that asset, so a knowledge base since deleted can
 * still leave. A reference counts as listed only with the same ID and type, so giving a listed ID
 * another type is an addition. An added reference must carry both, as this runs before a PATCH's
 * schema check; entries already stored are left as they are. Shared by {@link
 * AIApplicationResource} and the MCP {@code create_entity} tool so both refuse the same writes.
 * ADR:2026-12-09-the-server-draws-lineage-from-an-ai-applications-knowledge-bases
 */
public final class KnowledgeBaseLineageAuthorizer {
  static final String KNOWLEDGE_BASES = "knowledgeBases";

  private KnowledgeBaseLineageAuthorizer() {}

  /** Authorizes the change from {@code stored} (null on create) to {@code written}. */
  public static void authorize(
      final Authorizer authorizer,
      final SecurityContext securityContext,
      final AIApplication stored,
      final AIApplication written) {
    final List<EntityReference> before = stored == null ? List.of() : stored.getKnowledgeBases();
    final List<EntityReference> added = notListedIn(before, written.getKnowledgeBases());
    requireComplete(written, added);
    if (!added.isEmpty() || !notListedIn(written.getKnowledgeBases(), before).isEmpty()) {
      authorizer.authorize(
          securityContext, editLineage(AI_APPLICATION), application(stored, written));
    }
    for (final EntityReference knowledgeBase : added) {
      authorizer.authorize(
          securityContext,
          editLineage(knowledgeBase.getType()),
          new ResourceContext<>(
              knowledgeBase.getType(),
              knowledgeBase.getId(),
              knowledgeBase.getFullyQualifiedName()));
    }
  }

  static void requireComplete(final AIApplication written, final List<EntityReference> added) {
    if (added.stream()
        .anyMatch(reference -> reference.getId() == null || nullOrEmpty(reference.getType()))) {
      throw new IllegalArgumentException(
          String.format(
              "Every knowledge base added to AI application '%s' needs an id and a type",
              written.getName()));
    }
  }

  private static OperationContext editLineage(final String entityType) {
    return new OperationContext(entityType, MetadataOperation.EDIT_LINEAGE);
  }

  private static ResourceContextInterface application(
      final AIApplication stored, final AIApplication written) {
    return stored == null
        ? new CreateResourceContext<>(AI_APPLICATION, written)
        : new ResourceContext<>(AI_APPLICATION, stored.getId(), stored.getFullyQualifiedName());
  }

  /** Patches the stored application as the repository will, then authorizes what the patch adds. */
  public static void authorizePatch(
      final Authorizer authorizer,
      final SecurityContext securityContext,
      final AIApplication stored,
      final JsonPatch patch) {
    authorize(
        authorizer,
        securityContext,
        stored,
        JsonUtils.applyPatch(stored, patch, AIApplication.class));
  }

  /**
   * Whether a patch can change the list: it names {@code knowledgeBases}, or it writes the whole
   * document, which a consolidated edit diffs field by field. Other patches skip the stored read.
   */
  public static boolean patchMayChangeKnowledgeBases(final JsonPatch patch) {
    return JsonPatchUtils.replacesWholeDocument(patch)
        || JsonUtils.extractPatchedFields(patch).contains(KNOWLEDGE_BASES);
  }

  /** The references in {@code references} that {@code listed} does not hold with the same ID and type. */
  static List<EntityReference> notListedIn(
      final List<EntityReference> listed, final List<EntityReference> references) {
    final Set<Listed> keys =
        listOrEmpty(listed).stream().map(Listed::of).collect(Collectors.toSet());
    return listOrEmpty(references).stream()
        .filter(reference -> !keys.contains(Listed.of(reference)))
        .toList();
  }

  private record Listed(UUID id, String type) {
    static Listed of(final EntityReference reference) {
      return new Listed(reference.getId(), reference.getType());
    }
  }
}
