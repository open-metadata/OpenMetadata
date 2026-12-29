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
package org.openmetadata.service.search.security;

import static org.openmetadata.service.resources.context.ContextMemoryEvidenceAccess.RELATED_ENTITIES;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.resources.context.ContextMemoryEvidenceAccess;
import org.openmetadata.service.search.fitness.SearchClusterFitnessAnalyzer;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.CatalogPrincipal;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/** Applies the memory evidence visibility rule to documents read by either search engine. */
public final class ContextMemorySearchEvidence {
  private static final String INDEX = "_index";
  private static final String NESTED = "_nested";
  private static final String SOURCE = "_source";
  private static final String ENTITY_TYPE = "entityType";

  private final BiFunction<SecurityContext, List<EntityReference>, Set<UUID>> viewableIds;

  /** Search readers can outlive the authorizer installed at startup. */
  public ContextMemorySearchEvidence(final Supplier<Authorizer> authorizer) {
    this(
        (securityContext, references) ->
            new ViewPermissionFilter(authorizer.get()).viewableIds(securityContext, references));
  }

  ContextMemorySearchEvidence(
      final BiFunction<SecurityContext, List<EntityReference>, Set<UUID>> viewableIds) {
    this.viewableIds = viewableIds;
  }

  /** Search hits arrive as JSON strings. Typed responses carry entity hierarchies. */
  public Response redact(final Response response, final SubjectContext subject) {
    Response result = response;
    if (subject != null
        && !subject.isAdmin()
        && response.getStatus() == Response.Status.OK.getStatusCode()
        && response.getEntity() instanceof String json
        && json.contains("\"" + RELATED_ENTITIES + "\"")) {
      final JsonNode root = JsonUtils.readTree(json);
      final boolean removed = removeNestedEvidenceDetails(root);
      if (redact(groupsInResponse(root), subject) || removed) {
        result = Response.fromResponse(response).entity(root.toString()).build();
      }
    }
    return result;
  }

  public void redactVectorHits(
      final List<Map<String, Object>> hits,
      final SubjectContext subject,
      final boolean fileMemories) {
    if (subject != null && !subject.isAdmin()) {
      final List<VectorReferences> groups = new ArrayList<>();
      for (final Map<String, Object> hit : hits) {
        if ((fileMemories || Entity.CONTEXT_MEMORY.equals(hit.get(ENTITY_TYPE)))
            && hit.get(RELATED_ENTITIES) instanceof List<?> references) {
          groups.add(new VectorReferences(hit, (ArrayNode) JsonUtils.valueToTree(references)));
        }
      }
      if (redact(groups.stream().map(VectorReferences::references).toList(), subject)) {
        groups.forEach(
            group ->
                group
                    .hit()
                    .put(RELATED_ENTITIES, JsonUtils.convertValue(group.references(), List.class)));
      }
    }
  }

  private static List<ArrayNode> groupsInResponse(final JsonNode root) {
    final List<ArrayNode> groups = new ArrayList<>();
    for (final JsonNode hit : root.findParents(SOURCE)) {
      final JsonNode source = hit.path(SOURCE);
      final String index = normalizedIndex(hit);
      if (source.get(RELATED_ENTITIES) instanceof ArrayNode references
          && (Entity.CONTEXT_MEMORY.equals(source.path(ENTITY_TYPE).asText())
              || ContextMemorySearchVisibility.isMemoryListingIndex(index))) {
        groups.add(references);
      }
    }
    return groups;
  }

  private static boolean removeNestedEvidenceDetails(final JsonNode root) {
    boolean changed = false;
    for (final JsonNode candidate : root.findParents(NESTED)) {
      if (candidate instanceof ObjectNode hit
          && RELATED_ENTITIES.equals(hit.path(NESTED).path("field").asText())
          && isMemoryNestedHit(hit)) {
        // Nested hit metadata can carry evidence separately from _source.
        hit.retain(INDEX, "_id", NESTED, "_score", SOURCE);
        if (hit.path(SOURCE) instanceof ObjectNode reference) {
          ContextMemoryEvidenceAccess.retainSearchReferenceIdentity(reference);
        }
        changed = true;
      }
    }
    return changed;
  }

  private static boolean isMemoryNestedHit(final JsonNode hit) {
    final String index = normalizedIndex(hit);
    return index.isEmpty() || ContextMemorySearchVisibility.isMemoryListingIndex(index);
  }

  private static String normalizedIndex(final JsonNode hit) {
    return SearchClusterFitnessAnalyzer.stripRebuildSuffix(hit.path(INDEX).asText());
  }

  private boolean redact(final List<ArrayNode> groups, final SubjectContext subject) {
    boolean changed = false;
    if (!groups.isEmpty()) {
      final SecurityContext securityContext =
          new CatalogSecurityContext(
              new CatalogPrincipal(subject.user().getName(), subject.user().getEmail()),
              "https",
              SecurityContext.BASIC_AUTH,
              Set.of(),
              subject.isBot(),
              subject.impersonatedBy(),
              subject.requestedPersona());
      changed =
          ContextMemoryEvidenceAccess.redactSearchReferences(
              groups, references -> viewableIds.apply(securityContext, references));
    }
    return changed;
  }

  private record VectorReferences(Map<String, Object> hit, ArrayNode references) {}
}
