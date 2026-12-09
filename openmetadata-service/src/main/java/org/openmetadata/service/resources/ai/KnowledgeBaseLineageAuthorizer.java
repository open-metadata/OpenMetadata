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
 * The server draws a lineage edge from every knowledge base an AI application lists, so listing
 * one writes lineage between that asset and the application: it needs EditLineage on both, as
 * {@code PUT /v1/lineage} needs on an edge's ends. A reference counts as listed only with the same
 * ID and type, so giving a listed ID another type is checked too. Taking one off the list needs
 * nothing more, as it only removes the edge the server drew, and a knowledge base since deleted
 * can still leave the list. Shared by {@link AIApplicationResource} and the MCP {@code
 * create_entity} tool so both refuse the same writes.
 * ADR:2026-12-09-the-server-draws-lineage-from-an-ai-applications-knowledge-bases
 */
public final class KnowledgeBaseLineageAuthorizer {
  static final String KNOWLEDGE_BASES = "knowledgeBases";

  private KnowledgeBaseLineageAuthorizer() {}

  /** Authorizes the knowledge bases {@code written} lists that {@code stored} (null on create) did not. */
  public static void authorize(
      final Authorizer authorizer,
      final SecurityContext securityContext,
      final AIApplication stored,
      final AIApplication written) {
    final List<EntityReference> storedKnowledgeBases =
        stored == null ? List.of() : stored.getKnowledgeBases();
    final List<EntityReference> added =
        addedKnowledgeBases(storedKnowledgeBases, written.getKnowledgeBases());
    if (!added.isEmpty()) {
      authorizer.authorize(
          securityContext, editLineage(AI_APPLICATION), application(stored, written));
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

  /**
   * The knowledge bases in {@code written} that {@code stored} does not list with the same ID and
   * type. A reference without an ID or type is refused when the application is saved, so it needs
   * no check here.
   */
  static List<EntityReference> addedKnowledgeBases(
      final List<EntityReference> stored, final List<EntityReference> written) {
    final Set<Listed> listed =
        listOrEmpty(stored).stream().map(Listed::of).collect(Collectors.toSet());
    return listOrEmpty(written).stream()
        .filter(reference -> reference.getId() != null && reference.getType() != null)
        .filter(reference -> !listed.contains(Listed.of(reference)))
        .toList();
  }

  private record Listed(UUID id, String type) {
    static Listed of(final EntityReference reference) {
      return new Listed(reference.getId(), reference.getType());
    }
  }
}
