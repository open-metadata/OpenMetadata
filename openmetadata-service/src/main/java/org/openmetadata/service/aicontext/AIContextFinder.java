/*
 *  Copyright 2024 Collate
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
package org.openmetadata.service.aicontext;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.service.search.SearchClient.GLOBAL_SEARCH_ALIAS;
import static org.openmetadata.service.search.SearchConstants.ENTITY_TYPE;
import static org.openmetadata.service.search.SearchConstants.TAGS_FQN;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import jakarta.ws.rs.core.Response;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.search.SearchRequest;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.aicontext.KnowledgeItem;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.MetricRepository;
import org.openmetadata.service.search.vector.VectorIndexService;
import org.openmetadata.service.search.vector.utils.DTOs.VectorSearchResponse;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Mode B of the AI Context Platform: given a natural-language question and no chosen asset, run a
 * semantic search over the company-knowledge layer (glossary terms, metrics, Context Center
 * articles) and route each hit back to the candidate data assets it points to — glossary terms to
 * the assets tagged with them, metrics to the assets they are applied to, and articles to the
 * assets they are about. The agent gets both the business definitions and a set of candidate asset
 * FQNs to hand to {@code get_asset_context} (Mode A). Knowledge pills are intentionally excluded
 * here (they carry per-user visibility rules and are surfaced through the PBAC-checked Mode-A path).
 */
@Slf4j
public class AIContextFinder {
  private static final List<String> CONTEXT_ENTITY_TYPES =
      List.of(Entity.GLOSSARY_TERM, Entity.METRIC, Entity.PAGE);
  private static final Map<String, List<String>> CONTEXT_FILTER =
      Map.of("entityType", CONTEXT_ENTITY_TYPES);
  private static final int SEARCH_K = 100;
  private static final int CHUNK_DEDUP_OVERSAMPLE = 3;
  private static final int MAX_ASSETS_PER_ITEM = 10;
  private static final String METRIC_HIERARCHY_FIELDS = "parent,childrenCount";
  private static final int MAX_CONTENT_CHARS = 2000;
  private static final Set<KnowledgeItem.Type> REVIEWED_TYPES =
      Set.of(KnowledgeItem.Type.GLOSSARY_TERM, KnowledgeItem.Type.METRIC);

  private final SubjectContext subjectContext;
  private final Predicate<KnowledgeItem> canView;

  /** Stages read for hits that carry none, so each entity is read at most once per request. */
  private final Map<UUID, Boolean> governedEntities = new HashMap<>();

  public AIContextFinder() {
    this(null, item -> true);
  }

  /**
   * @param subjectContext the caller's subject, threaded into the candidate-asset search so
   *     glossary-routed candidates are RBAC-filtered to assets the caller can see. Null means
   *     server-internal use with no caller to scope to.
   * @param canView the caller's per-item check; a knowledge hit it rejects is neither returned nor
   *     routed to candidate assets.
   */
  public AIContextFinder(SubjectContext subjectContext, Predicate<KnowledgeItem> canView) {
    this.subjectContext = subjectContext;
    this.canView = canView;
  }

  public record CandidateAsset(String fullyQualifiedName, String entityType, String via) {}

  public record FoundContext(List<KnowledgeItem> items, List<CandidateAsset> candidateAssets) {
    public boolean isEmpty() {
      return items.isEmpty();
    }
  }

  public FoundContext find(String query, int size) {
    Map<String, KnowledgeItem> items = new LinkedHashMap<>();
    Map<String, CandidateAsset> candidates = new LinkedHashMap<>();
    VectorSearchResponse response = searchKnowledge(query, size);
    if (response != null && response.getHits() != null) {
      for (Map<String, Object> hit : response.getHits()) {
        if (items.size() >= size) {
          break;
        }
        collectHit(hit, items, candidates);
      }
    }
    return new FoundContext(new ArrayList<>(items.values()), new ArrayList<>(candidates.values()));
  }

  /**
   * The vector index carries no metric hierarchy, so a parent metric and its variants came back as
   * unrelated items. It is read from the entity store instead: a chunk is rewritten only when its
   * embedded text changes, so a count kept there would go stale when a variant is added. Only the
   * find_context tool calls this: ai-platform parses the REST find response strictly, so an older
   * ai-platform would drop every item carrying a field its spec does not know.
   *
   * @param visibleToCaller the metrics as the caller may read them: a parent the caller may not
   *     view is dropped and only the variants they may view are counted
   *     (ADR:2026-10-31-metric-and-metric-group-responses-hide-relations-the-viewer-cannot-see).
   */
  public static void attachMetricHierarchy(
      List<KnowledgeItem> items, UnaryOperator<List<Metric>> visibleToCaller) {
    List<KnowledgeItem> metrics =
        items.stream().filter(item -> item.getType() == KnowledgeItem.Type.METRIC).toList();
    if (!metrics.isEmpty()) {
      MetricRepository repository = (MetricRepository) Entity.getEntityRepository(Entity.METRIC);
      List<Metric> stored =
          repository.getByNames(
              null,
              metrics.stream().map(KnowledgeItem::getFullyQualifiedName).toList(),
              repository.getFields(METRIC_HIERARCHY_FIELDS),
              Include.NON_DELETED);
      Map<String, Metric> byName =
          visibleToCaller.apply(stored).stream()
              .collect(Collectors.toMap(Metric::getFullyQualifiedName, Function.identity()));
      metrics.forEach(item -> withHierarchy(item, byName.get(item.getFullyQualifiedName())));
    }
  }

  private static void withHierarchy(KnowledgeItem item, Metric metric) {
    if (metric != null) {
      item.withParent(metric.getParent()).withChildrenCount(metric.getChildrenCount());
    }
  }

  /**
   * Items are keyed by type + FQN. The vector index holds one document per body chunk — a long
   * article matches once per relevant chunk and would otherwise appear repeatedly, blowing the
   * caller's size budget with duplicates; first (highest-scoring) chunk wins. Type is part of the
   * key because knowledge types can share an FQN (a metric and a page both named "Revenue") — an
   * FQN-only key would drop the second item along with the assets it routes to. A hit that is not
   * Approved, or that the caller cannot view, is skipped before routing, so the assets it would
   * route to are not suggested through it.
   */
  void collectHit(
      Map<String, Object> hit,
      Map<String, KnowledgeItem> items,
      Map<String, CandidateAsset> candidates) {
    KnowledgeItem item = toKnowledgeItem(hit);
    if (item != null) {
      String itemKey = item.getType().value() + ":" + item.getFullyQualifiedName();
      if (!items.containsKey(itemKey)
          && isApprovedForContext(hit, item.getType())
          && canView.test(item)) {
        items.put(itemKey, item);
        for (CandidateAsset asset : routeToAssets(hit, item)) {
          // FQNs are only unique per entity type (a chart and a dashboard under the same service
          // can share one) — a name-only key would silently drop the second asset.
          candidates.putIfAbsent(asset.entityType() + ":" + asset.fullyQualifiedName(), asset);
        }
      }
    }
  }

  private VectorSearchResponse searchKnowledge(String query, int size) {
    VectorSearchResponse response = null;
    if (Entity.getSearchRepository().isVectorEmbeddingEnabled()) {
      VectorIndexService service = Entity.getSearchRepository().getVectorIndexService();
      if (service != null) {
        try {
          // Over-fetch: collectHit dedupes chunk documents per FQN, so a long item occupying
          // several top hits would otherwise shrink the page below the requested size. The KNN
          // k (SEARCH_K) caps the real result set regardless.
          response =
              service.search(
                  query, CONTEXT_FILTER, size * CHUNK_DEDUP_OVERSAMPLE, 0, SEARCH_K, 0.0);
        } catch (Exception e) {
          LOG.warn("AIContext find: vector search failed: {}", e.getMessage());
        }
      }
    }
    return response;
  }

  static KnowledgeItem toKnowledgeItem(Map<String, Object> hit) {
    KnowledgeItem item = null;
    String fqn = asString(hit.get("fullyQualifiedName"));
    KnowledgeItem.Type kind = knowledgeType(asString(hit.get("entityType")));
    if (!nullOrEmpty(fqn) && kind != null) {
      item =
          new KnowledgeItem()
              .withType(kind)
              .withName(asString(hit.get("name")))
              .withDisplayName(asString(hit.get("displayName")))
              .withFullyQualifiedName(fqn)
              .withContent(content(hit));
    }
    return item;
  }

  /**
   * Draft / in-review glossary terms and metrics are untrusted as business-rule context — mirror the
   * Approved filter the asset-anchored path applies in {@link AIContextBuilder}. Articles keep their
   * existing behavior. Vector chunk docs carry no stage, so a term or metric hit without one is
   * judged on its entity, and dropped when that cannot be read
   * (ADR:2026-11-03-only-approved-definitions-reach-ai-context-as-governed-knowledge).
   */
  boolean isApprovedForContext(Map<String, Object> hit, KnowledgeItem.Type kind) {
    String status = asString(hit.get("entityStatus"));
    return !REVIEWED_TYPES.contains(kind)
        || (nullOrEmpty(status)
            ? governedEntities.computeIfAbsent(
                resolveKnowledgeId(hit), id -> isGovernedEntity(kind, id))
            : EntityStatus.APPROVED.value().equals(status));
  }

  /** One unreadable entity drops its hit rather than failing the whole search. */
  private static boolean isGovernedEntity(KnowledgeItem.Type kind, UUID id) {
    boolean governed = false;
    if (id != null) {
      try {
        EntityInterface<?> entity =
            Entity.getEntityOrNull(kind.value(), id, "", Include.NON_DELETED);
        governed = entity != null && AIContextBuilder.isGovernedDefinition(entity);
      } catch (RuntimeException e) {
        LOG.warn("AIContext find: dropping {} {}: {}", kind.value(), id, e.getMessage());
      }
    }
    return governed;
  }

  static KnowledgeItem.Type knowledgeType(String entityType) {
    KnowledgeItem.Type type = null;
    try {
      if (!nullOrEmpty(entityType)) {
        type = KnowledgeItem.Type.fromValue(entityType);
      }
    } catch (IllegalArgumentException e) {
      LOG.debug("AIContext find: unmapped knowledge entityType {}", entityType);
    }
    return type;
  }

  static String content(Map<String, Object> hit) {
    String passage = asString(hit.get("textToLLMContext"));
    String content =
        nullOrEmpty(passage)
            ? PromptText.forContentRead(asString(hit.get("description")))
            : readPassage(asString(hit.get("entityType")), passage);
    return content == null || content.length() <= MAX_CONTENT_CHARS
        ? content
        : content.substring(0, MAX_CONTENT_CHARS) + "…";
  }

  /**
   * An article's passage is indexed as it is stored. Others lost their tags on the way, and that of
   * a metric holds its formula as written, where {@code a <b AND c> d} is no markup.
   */
  private static String readPassage(String entityType, String passage) {
    return Entity.PAGE.equals(entityType)
        ? PromptText.forContentRead(passage)
        : PromptText.withoutImages(AIContextBuilder.unescapeRichText(passage));
  }

  private List<CandidateAsset> routeToAssets(Map<String, Object> hit, KnowledgeItem item) {
    List<CandidateAsset> assets = new ArrayList<>();
    UUID id = resolveKnowledgeId(hit);
    String via = item.getFullyQualifiedName();
    switch (item.getType()) {
      case GLOSSARY_TERM -> addRefs(assets, searchAssetsByTag(via), via);
      case METRIC -> addRefs(
          assets, findRelated(id, Entity.METRIC, Relationship.APPLIED_TO, true), via);
      case PAGE -> addRefs(assets, findRelated(id, Entity.PAGE, Relationship.HAS, false), via);
      default -> LOG.debug("AIContext find: no routing for type {}", item.getType());
    }
    return assets;
  }

  private static void addRefs(List<CandidateAsset> assets, List<EntityReference> refs, String via) {
    for (EntityReference ref : refs) {
      if (assets.size() < MAX_ASSETS_PER_ITEM) {
        assets.add(new CandidateAsset(ref.getFullyQualifiedName(), ref.getType(), via));
      }
    }
  }

  private static List<EntityReference> findRelated(
      UUID id, String entityType, Relationship relationship, boolean toSide) {
    List<EntityReference> refs = new ArrayList<>();
    if (id != null) {
      try {
        refs =
            toSide
                ? Entity.getEntityRepository(entityType).findTo(id, entityType, relationship, null)
                : Entity.getEntityRepository(entityType)
                    .findFrom(id, entityType, relationship, null);
      } catch (Exception e) {
        LOG.warn("AIContext find: relationship lookup failed for {}: {}", id, e.getMessage());
      }
    }
    return refs;
  }

  private List<EntityReference> searchAssetsByTag(String tagFqn) {
    List<EntityReference> refs = new ArrayList<>();
    try {
      SearchRequest request =
          tagSearchRequest(
              tagFqn,
              Entity.getSearchRepository().getIndexOrAliasName(GLOBAL_SEARCH_ALIAS),
              MAX_ASSETS_PER_ITEM,
              List.of());
      Response response = Entity.getSearchRepository().search(request, subjectContext);
      parseTagHits((String) response.getEntity(), refs);
    } catch (Exception e) {
      LOG.warn("AIContext find: tag search failed for {}: {}", tagFqn, e.getMessage());
    }
    return refs;
  }

  /**
   * The tag is matched by a filter, never by query text: the data-asset query builders also run the
   * text through a multi_match over every search field, so a long FQN there overflows OpenSearch's
   * 1024-clause limit and fails most shards.
   */
  static SearchRequest tagSearchRequest(
      String tagFqn, String index, int size, List<String> excludedTypes) {
    return new SearchRequest()
        .withQuery("*")
        .withQueryFilter(taggedWith(tagFqn, excludedTypes))
        .withSize(size)
        .withIndex(index)
        .withFrom(0)
        .withFetchSource(true)
        .withTrackTotalHits(false)
        .withSortFieldParam("_score")
        .withDeleted(false)
        .withSortOrder("desc")
        // Routing only reads identity fields; restricting _source keeps the tag search
        // light on assets with large documents (wide tables, long descriptions).
        .withIncludeSourceFields(List.of("fullyQualifiedName", "entityType"));
  }

  private static String taggedWith(String tagFqn, List<String> excludedTypes) {
    Map<String, Object> bool = new LinkedHashMap<>();
    bool.put("filter", Map.of("term", Map.of(TAGS_FQN, tagFqn)));
    if (!excludedTypes.isEmpty()) {
      bool.put("must_not", Map.of("terms", Map.of(ENTITY_TYPE, excludedTypes)));
    }
    return JsonUtils.pojoToJson(Map.of("query", Map.of("bool", bool)));
  }

  static void parseTagHits(String json, List<EntityReference> refs) {
    ArrayNode hits = (ArrayNode) JsonUtils.extractValue(json, "hits", "hits");
    if (hits != null) {
      for (JsonNode hit : hits) {
        JsonNode source = hit.path("_source");
        String fqn = source.path("fullyQualifiedName").asText(null);
        String type = source.path("entityType").asText(null);
        if (fqn != null && type != null) {
          refs.add(new EntityReference().withFullyQualifiedName(fqn).withType(type));
        }
      }
    }
  }

  /**
   * The knowledge entity's id from a vector hit. Legacy entity docs carry {@code id}; chunk docs
   * from the dedicated chunk index carry only {@code parentId} (which is the entity id) — without
   * the fallback, metric/page hits surfaced from chunk docs would route to zero candidate assets.
   */
  static UUID resolveKnowledgeId(Map<String, Object> hit) {
    Object rawId = hit.get("id");
    return parseId(rawId != null ? rawId : hit.get("parentId"));
  }

  private static UUID parseId(Object value) {
    UUID id = null;
    if (value != null) {
      try {
        id = UUID.fromString(value.toString());
      } catch (IllegalArgumentException e) {
        LOG.debug("AIContext find: hit missing valid id: {}", value);
      }
    }
    return id;
  }

  private static String asString(Object value) {
    return value == null ? null : value.toString();
  }
}
