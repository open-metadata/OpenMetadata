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

package org.openmetadata.service.search.lineage;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.openmetadata.schema.api.lineage.EsLineageData;
import org.openmetadata.schema.type.EntityReference;

/**
 * The visibility rule for the {@code upstreamLineage} entries of a search document, one per
 * incoming edge, wherever a response returns them: a lineage node or a search hit.
 *
 * <ul>
 *   <li>An entry stays only when the caller may view its upstream asset ({@code fromEntity}); it
 *       goes with its column mappings and SQL. An entry whose upstream asset cannot be identified
 *       goes too.
 *   <li>A kept entry keeps its pipeline or stored procedure only when the caller may view it.
 *       Otherwise the reference goes, with its type and the edge id that names it.
 *   <li>The document keeps an edge's SQL, stored once per document in {@code lineageSqlQueries}
 *       and named by each entry's {@code sqlQueryKey}, only while a kept entry names it. A
 *       document whose entries are not in the response keeps none of it.
 * </ul>
 *
 * The decision itself is made by the caller, in one batch over {@link #references}.
 */
public final class UpstreamLineageEntries {
  static final String FIELD = "upstreamLineage";
  static final String SQL_QUERIES = "lineageSqlQueries";
  private static final String SQL_QUERY_KEY = "sqlQueryKey";
  private static final String FROM_ENTITY = "fromEntity";
  private static final String PIPELINE = "pipeline";
  private static final String PIPELINE_ENTITY_TYPE = "pipelineEntityType";
  // Built from the pipeline's type and id, so it names the pipeline too.
  private static final String EDGE_ID = "docId";
  private static final List<String> PIPELINE_FIELDS =
      List.of(PIPELINE, PIPELINE_ENTITY_TYPE, EDGE_ID);
  private static final String ID = "id";
  private static final String TYPE = "type";

  // Never authorized and never viewable: it stands for a reference this rule cannot identify.
  static final EntityReference UNRESOLVABLE =
      new EntityReference().withId(new UUID(0L, 0L)).withType("unresolvable");

  private UpstreamLineageEntries() {}

  /**
   * The document's entries, made mutable in place. A document whose entries cannot be read loses
   * them, rather than keeping entries this rule could not check.
   */
  @SuppressWarnings("unchecked")
  static List<Map<String, Object>> of(Map<String, Object> document) {
    List<Map<String, Object>> readable = new ArrayList<>();
    if (document != null && document.get(FIELD) != null) {
      if (document.get(FIELD) instanceof List<?> entries) {
        for (Object entry : entries) {
          if (entry instanceof Map<?, ?> map) {
            readable.add((Map<String, Object>) map);
          }
        }
      }
      document.put(FIELD, readable);
    }
    return readable;
  }

  /** The assets {@code document}'s entries name, read without changing the document. */
  public static void addReferencesOf(Map<?, ?> document, Map<UUID, EntityReference> into) {
    if (document != null && document.get(FIELD) instanceof List<?> entries) {
      for (Object entry : entries) {
        if (entry instanceof Map<?, ?> map) {
          addReference(into, mapRef(map.get(FROM_ENTITY), null));
          Object type = map.get(PIPELINE_ENTITY_TYPE);
          addReference(into, mapRef(map.get(PIPELINE), type == null ? null : type.toString()));
        }
      }
    }
  }

  /** The assets {@code entries} name, to be decided in one batch; unidentifiable ones are left out. */
  static void addReferences(List<Map<String, Object>> entries, Map<UUID, EntityReference> into) {
    for (Map<String, Object> entry : entries) {
      addReference(into, upstreamOf(entry));
      addReference(into, pipelineOf(entry));
    }
  }

  /** Applies the rule to {@code document}, given the ids of the assets the caller may view. */
  public static void retainViewable(Map<String, Object> document, Set<UUID> viewable) {
    List<Map<String, Object>> entries = of(document);
    retainViewable(entries, viewable);
    retainSqlNamedBy(entries, document);
  }

  /** Applies the rule to {@code entries}, given the ids of the assets the caller may view. */
  static void retainViewable(List<Map<String, Object>> entries, Set<UUID> viewable) {
    entries.removeIf(entry -> !viewable.contains(upstreamOf(entry).getId()));
    entries.stream()
        .filter(entry -> !isViewable(pipelineOf(entry), viewable))
        .forEach(entry -> PIPELINE_FIELDS.forEach(entry::remove));
  }

  private static void retainSqlNamedBy(
      List<Map<String, Object>> entries, Map<String, Object> document) {
    if (document != null && document.get(SQL_QUERIES) != null) {
      Set<String> named =
          entries.stream()
              .map(entry -> entry.get(SQL_QUERY_KEY))
              .filter(Objects::nonNull)
              .map(String::valueOf)
              .collect(Collectors.toSet());
      Map<String, Object> kept = new LinkedHashMap<>();
      if (document.get(SQL_QUERIES) instanceof Map<?, ?> queries) {
        queries.forEach(
            (key, sql) -> {
              if (named.contains(String.valueOf(key))) {
                kept.put(String.valueOf(key), sql);
              }
            });
      }
      document.put(SQL_QUERIES, kept);
    }
  }

  /**
   * The pipeline or stored procedure attached to {@code edge}, or null when none is set. Fails
   * closed with {@link #UNRESOLVABLE} when a pipeline payload is present but lacks a valid UUID or
   * type so callers never leak an unchecked reference.
   */
  public static EntityReference edgePipeline(EsLineageData edge) {
    EntityReference result = null;
    if (edge != null && edge.getPipeline() != null) {
      result = resolveEdgePipeline(edge.getPipeline(), edge.getPipelineEntityType());
    }
    return result;
  }

  public static boolean isResolvable(EntityReference ref) {
    return ref != null && ref != UNRESOLVABLE;
  }

  private static EntityReference resolveEdgePipeline(Object pipeline, String storedType) {
    EntityReference resolved;
    if (pipeline instanceof EntityReference ref) {
      String type = !nullOrEmpty(storedType) ? storedType : ref.getType();
      resolved = reference(ref.getId(), type);
    } else {
      resolved = mapRef(pipeline, storedType);
    }
    return resolved != null ? resolved : UNRESOLVABLE;
  }

  /**
   * A reference stored as a map, or null when there is none. One that cannot be resolved to a type
   * and id cannot be checked, so it counts as naming an asset the caller cannot view. A pipeline is
   * stored as its whole entity, which carries no type of its own: {@code storedType} is the type
   * kept beside it, and wins.
   */
  static EntityReference mapRef(Object value, String storedType) {
    EntityReference result = null;
    if (value instanceof Map<?, ?> map && !map.isEmpty()) {
      Object type = !nullOrEmpty(storedType) ? storedType : map.get(TYPE);
      EntityReference ref = reference(map.get(ID), type);
      result = ref != null ? ref : UNRESOLVABLE;
    }
    return result;
  }

  static EntityReference reference(Object id, Object type) {
    EntityReference result = null;
    if (id != null && type != null && !nullOrEmpty(type.toString())) {
      try {
        result =
            new EntityReference().withId(UUID.fromString(id.toString())).withType(type.toString());
      } catch (IllegalArgumentException e) {
        result = null;
      }
    }
    return result;
  }

  static void addReference(Map<UUID, EntityReference> references, EntityReference ref) {
    if (isResolvable(ref)) {
      references.putIfAbsent(ref.getId(), ref);
    }
  }

  private static EntityReference upstreamOf(Map<String, Object> entry) {
    EntityReference upstream = mapRef(entry.get(FROM_ENTITY), null);
    return upstream != null ? upstream : UNRESOLVABLE;
  }

  private static EntityReference pipelineOf(Map<String, Object> entry) {
    Object type = entry.get(PIPELINE_ENTITY_TYPE);
    return mapRef(entry.get(PIPELINE), type == null ? null : type.toString());
  }

  private static boolean isViewable(EntityReference ref, Set<UUID> viewable) {
    return ref == null || viewable.contains(ref.getId());
  }
}
