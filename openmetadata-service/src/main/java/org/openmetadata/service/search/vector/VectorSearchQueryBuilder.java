package org.openmetadata.service.search.vector;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.experimental.UtilityClass;
import org.openmetadata.schema.entity.context.ContextMemorySourceType;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.schema.entity.context.MemoryVisibility;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.search.indexes.ContextMemoryIndex;
import org.openmetadata.service.search.opensearch.queries.OpenSearchQueryBuilderFactory;
import org.openmetadata.service.search.security.ContextMemoryAnchorPins;
import org.openmetadata.service.search.security.ContextMemorySearchVisibility;
import org.openmetadata.service.security.policyevaluator.SubjectContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@UtilityClass
public class VectorSearchQueryBuilder {
  private static final Logger LOG = LoggerFactory.getLogger(VectorSearchQueryBuilder.class);
  private static final String ANY = "__ANY__";
  private static final String NONE = "__NONE__";
  public static final int DEFAULT_KNN_NUM_CANDIDATES_MULTIPLIER = 2;
  private static final ObjectMapper CLAUSE_MAPPER = new ObjectMapper();
  public static final int ES_MAX_KNN_NUM_CANDIDATES = 10_000;
  static final int FILE_MEMORY_CANDIDATE_LIMIT = 100;

  /**
   * Consulted only for its engine-independent predicates ({@code isSubjectResolvable}) and field
   * constants, so this builder decides who is restricted from the
   * same rule the search managers use. The factory is irrelevant here — this class renders raw
   * JSON, never OMQueryBuilder clauses.
   */
  private static final ContextMemorySearchVisibility MEMORY_VISIBILITY =
      new ContextMemorySearchVisibility(new OpenSearchQueryBuilderFactory());

  /**
   * Build a full search request body (size + _source + query) for standalone vector search. Context
   * memory visibility is enforced fail-closed: with no subject, only org-wide memories match. See
   * {@link #appendMemoryVisibilityClause}.
   */
  public static String build(
      float[] vector,
      int size,
      int from,
      int k,
      Map<String, List<String>> filters,
      double threshold) {
    return build(vector, size, from, k, filters, threshold, null);
  }

  /** As {@link #build}, constraining context memories to those {@code subjectContext} may see. */
  public static String build(
      float[] vector,
      int size,
      int from,
      int k,
      Map<String, List<String>> filters,
      double threshold,
      SubjectContext subjectContext) {
    return build(
        vector,
        new VectorSearchParameters(
            null, filters, size, from, k, threshold, null, subjectContext, null));
  }

  /** Build an OpenSearch request without admitting anchors whose access has not been evaluated. */
  public static String build(float[] vector, VectorSearchParameters parameters) {
    return build(vector, parameters, Set.of());
  }

  /** As above, with the anchors the request pins already evaluated for its subject. */
  static String build(
      float[] vector, VectorSearchParameters parameters, Set<String> readableAnchorIds) {
    return build(vector, parameters, readableAnchorIds, null);
  }

  /** As above, additionally pushing a compiled RBAC filter clause into {@code knn.filter}. */
  static String build(
      float[] vector,
      VectorSearchParameters parameters,
      Set<String> readableAnchorIds,
      String rbacFilterJson) {
    StringBuilder sb =
        new StringBuilder(512)
            .append("{\"size\":")
            .append(parameters.size())
            .append(",\"from\":")
            .append(parameters.from())
            .append(",\"_source\":{\"excludes\":[\"embedding\"]}")
            .append(",\"query\":");
    appendKnnQuery(sb, vector, parameters, readableAnchorIds, rbacFilterJson);
    sb.append('}');
    return sb.toString();
  }

  /**
   * Build only the KNN query JSON (no size/_source wrapper). Used by hybrid search to embed as a
   * sub-query inside a hybrid query. Context memory visibility is enforced fail-closed.
   */
  public static String buildQuery(
      float[] vector, int k, Map<String, List<String>> filters, double threshold) {
    return buildQuery(vector, k, filters, threshold, null);
  }

  /**
   * As {@link #buildQuery}, constraining context memories to those {@code subjectContext} may see.
   */
  public static String buildQuery(
      float[] vector,
      int k,
      Map<String, List<String>> filters,
      double threshold,
      SubjectContext subjectContext) {
    VectorSearchParameters parameters =
        new VectorSearchParameters(null, filters, 0, 0, k, threshold, null, subjectContext, null);
    return buildQuery(vector, parameters, Set.of());
  }

  /** As above, with the anchors the request pins already evaluated for its subject. */
  public static String buildQuery(
      float[] vector, VectorSearchParameters parameters, Set<String> readableAnchorIds) {
    return buildQuery(vector, parameters, readableAnchorIds, null);
  }

  /** As above, additionally pushing a compiled RBAC filter clause into {@code knn.filter}. */
  public static String buildQuery(
      float[] vector,
      VectorSearchParameters parameters,
      Set<String> readableAnchorIds,
      String rbacFilterJson) {
    StringBuilder sb = new StringBuilder(512);
    appendKnnQuery(sb, vector, parameters, readableAnchorIds, rbacFilterJson);
    return sb.toString();
  }

  private static void appendKnnQuery(
      StringBuilder sb,
      float[] vector,
      VectorSearchParameters parameters,
      Set<String> readableAnchorIds,
      String rbacFilterJson) {
    sb.append("{\"knn\":{\"embedding\":{\"vector\":").append(Arrays.toString(vector));

    // OpenSearch KNN supports either min_score or k, not both. When min_score is set,
    // it returns all neighbors above the threshold (unbounded count, capped by the outer
    // "size" parameter). When k is set, it returns exactly k nearest neighbors.
    if (parameters.threshold() > 0.0) {
      sb.append(",\"min_score\":").append(parameters.threshold());
    } else {
      sb.append(",\"k\":").append(parameters.k());
    }

    // Build filter inside knn for efficient k-NN filtering
    sb.append(",\"filter\":{\"bool\":{\"must\":[");
    appendFilterMustClauses(sb, parameters.filters(), parameters.queryFilter());
    sb.append("]"); // close must array
    appendSecurityFilters(sb, parameters, readableAnchorIds, rbacFilterJson);
    sb.append("}}"); // close bool and filter

    sb.append("}}}"); // close embedding, knn, query
  }

  /**
   * The OpenSearch kNN clause of {@link #buildQuery}, plus {@code ignore_unmapped}: a shard whose
   * mapping has no {@code embedding} field then skips this clause instead of failing, which would
   * take every other clause of the request down with it. Usable inside {@code bool} and {@code
   * function_score}.
   */
  public static String buildQueryClause(
      float[] vector, VectorSearchParameters parameters, Set<String> readableAnchorIds) {
    return buildQueryClause(vector, parameters, readableAnchorIds, null);
  }

  /** As above, additionally pushing a compiled RBAC filter clause into {@code knn.filter}. */
  public static String buildQueryClause(
      float[] vector,
      VectorSearchParameters parameters,
      Set<String> readableAnchorIds,
      String rbacFilterJson) {
    ObjectNode root = readObject(buildQuery(vector, parameters, readableAnchorIds, rbacFilterJson));
    ((ObjectNode) root.path("knn").path("embedding")).put("ignore_unmapped", true);
    return root.toString();
  }

  /**
   * The Elasticsearch {@code knn} query clause, usable inside {@code bool} and {@code
   * function_score}. {@code k} is per shard. The threshold is on the score scale {@code (1 +
   * cosine) / 2}, while Elasticsearch's {@code similarity} takes the raw cosine, so it is sent as
   * {@code 2 * threshold - 1}. A field with no mapping matches nothing from Elasticsearch 8.16.
   */
  public static String buildNativeESQueryClause(
      float[] vector,
      VectorSearchParameters parameters,
      int numCandidatesMultiplier,
      Set<String> readableAnchorIds) {
    return buildNativeESQueryClause(
        vector, parameters, numCandidatesMultiplier, readableAnchorIds, null);
  }

  /** As above, additionally pushing a compiled RBAC filter clause into {@code knn.filter}. */
  public static String buildNativeESQueryClause(
      float[] vector,
      VectorSearchParameters parameters,
      int numCandidatesMultiplier,
      Set<String> readableAnchorIds,
      String rbacFilterJson) {
    StringBuilder sb = new StringBuilder(512);
    appendNativeKnnHead(sb, vector, parameters, numCandidatesMultiplier);
    sb.append(",\"filter\":{\"bool\":{\"must\":[");
    appendFilterMustClauses(sb, parameters.filters(), parameters.queryFilter());
    sb.append("]");
    appendSecurityFilters(sb, parameters, readableAnchorIds, rbacFilterJson);
    sb.append("}}}}");
    return readObject(sb.toString()).toString();
  }

  /** The field, vector, {@code k}, candidates and, above a 0 threshold, the raw-cosine similarity. */
  private static void appendNativeKnnHead(
      StringBuilder sb, float[] vector, VectorSearchParameters parameters, int multiplier) {
    int k = Math.min(parameters.k(), ES_MAX_KNN_NUM_CANDIDATES);
    sb.append("{\"knn\":{\"field\":\"embedding\",\"query_vector\":")
        .append(Arrays.toString(vector))
        .append(",\"k\":")
        .append(k)
        .append(",\"num_candidates\":")
        .append(numCandidates(k, multiplier));
    if (parameters.threshold() > 0.0) {
      sb.append(",\"similarity\":").append(2 * parameters.threshold() - 1);
    }
  }

  private static ObjectNode readObject(String json) {
    ObjectNode node;
    try {
      node = (ObjectNode) CLAUSE_MAPPER.readTree(json);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Built an invalid kNN clause: " + e.getOriginalMessage(), e);
    }
    return node;
  }

  public static String buildNativeESQuery(
      float[] vector, int size, int from, int k, Map<String, List<String>> filters) {
    return buildNativeESQuery(
        vector, size, from, k, filters, DEFAULT_KNN_NUM_CANDIDATES_MULTIPLIER);
  }

  public static String buildNativeESQuery(
      float[] vector,
      int size,
      int from,
      int k,
      Map<String, List<String>> filters,
      int numCandidatesMultiplier) {
    return buildNativeESQuery(vector, size, from, k, filters, numCandidatesMultiplier, null);
  }

  /**
   * As {@link #buildNativeESQuery}, constraining context memories to those {@code subjectContext}
   * may see. Memory entity documents and their chunk documents carry the same visibility fields.
   */
  public static String buildNativeESQuery(
      float[] vector,
      int size,
      int from,
      int k,
      Map<String, List<String>> filters,
      int numCandidatesMultiplier,
      SubjectContext subjectContext) {
    VectorSearchParameters parameters =
        new VectorSearchParameters(null, filters, size, from, k, 0.0, null, subjectContext, null);
    return buildNativeESQuery(vector, parameters, numCandidatesMultiplier);
  }

  /** Build an Elasticsearch request without admitting anchors whose access has not been evaluated. */
  public static String buildNativeESQuery(
      float[] vector, VectorSearchParameters parameters, int numCandidatesMultiplier) {
    return buildNativeESQuery(vector, parameters, numCandidatesMultiplier, Set.of());
  }

  /** As above, with the anchors the request pins already evaluated for its subject. */
  static String buildNativeESQuery(
      float[] vector,
      VectorSearchParameters parameters,
      int numCandidatesMultiplier,
      Set<String> readableAnchorIds) {
    return buildNativeESQuery(vector, parameters, numCandidatesMultiplier, readableAnchorIds, null);
  }

  /** As above, additionally pushing a compiled RBAC filter clause into {@code knn.filter}. */
  static String buildNativeESQuery(
      float[] vector,
      VectorSearchParameters parameters,
      int numCandidatesMultiplier,
      Set<String> readableAnchorIds,
      String rbacFilterJson) {
    // Compute in long to avoid int overflow when k * numCandidatesMultiplier exceeds
    // Integer.MAX_VALUE; clamp to Elasticsearch's engine maximum of 10,000 so any admitted k
    // (MAX_K = 10_000) yields a valid request — Elasticsearch rejects num_candidates above
    // 10,000 with a 400.
    StringBuilder sb =
        new StringBuilder(512)
            .append("{\"size\":")
            .append(parameters.size())
            .append(",\"from\":")
            .append(parameters.from())
            .append(",\"_source\":{\"excludes\":[\"embedding\"]}")
            .append(",\"knn\":{")
            .append("\"field\":\"embedding\"")
            .append(",\"query_vector\":")
            .append(Arrays.toString(vector))
            .append(",\"k\":")
            .append(parameters.k())
            .append(",\"num_candidates\":")
            .append(numCandidates(parameters.k(), numCandidatesMultiplier));

    sb.append(",\"filter\":{\"bool\":{\"must\":[");
    appendFilterMustClauses(sb, parameters.filters(), parameters.queryFilter());
    sb.append("]");
    appendSecurityFilters(sb, parameters, readableAnchorIds, rbacFilterJson);
    sb.append("}}");
    sb.append("}}");
    return sb.toString();
  }

  private static int numCandidates(int k, int multiplier) {
    return (int) Math.max(100, Math.min((long) k * multiplier, ES_MAX_KNN_NUM_CANDIDATES));
  }

  static String buildOpenSearchFileAnchorProbe(
      float[] vector, VectorSearchParameters parameters, String rbacFilterJson) {
    return fileAnchorProbe(
        "query",
        Map.of(
            "knn",
            Map.of(
                "embedding",
                Map.of(
                    "vector", vector,
                    "k", FILE_MEMORY_CANDIDATE_LIMIT,
                    "filter", fileAnchorProbeFilter(parameters, rbacFilterJson)))));
  }

  static String buildElasticSearchFileAnchorProbe(
      float[] vector,
      VectorSearchParameters parameters,
      String rbacFilterJson,
      int numCandidatesMultiplier) {
    return fileAnchorProbe(
        "knn",
        Map.of(
            "field",
            "embedding",
            "query_vector",
            vector,
            "k",
            FILE_MEMORY_CANDIDATE_LIMIT,
            "num_candidates",
            numCandidates(FILE_MEMORY_CANDIDATE_LIMIT, numCandidatesMultiplier),
            "filter",
            fileAnchorProbeFilter(parameters, rbacFilterJson)));
  }

  private static String fileAnchorProbe(String queryKey, Map<String, Object> query) {
    return JsonUtils.pojoToJson(
        Map.of(
            "size",
            FILE_MEMORY_CANDIDATE_LIMIT,
            "_source",
            List.of(ContextMemoryIndex.FIELD_ANCHOR_ID),
            "track_total_hits",
            false,
            "timeout",
            "30s",
            queryKey,
            query));
  }

  private static JsonNode fileAnchorProbeFilter(
      VectorSearchParameters parameters, String rbacFilterJson) {
    final Map<String, List<String>> filters =
        new HashMap<>(parameters.filters() == null ? Map.of() : parameters.filters());
    filters.put(ContextMemorySearchVisibility.FIELD_ENTITY_TYPE, List.of(Entity.CONTEXT_MEMORY));
    filters.put("sourceType", List.of(ContextMemorySourceType.FILE_EXTRACTION.value()));
    filters.put(ContextMemoryIndex.FIELD_STATUS, List.of(ContextMemoryStatus.APPROVED.value()));
    filters.put(
        ContextMemorySearchVisibility.FIELD_VISIBILITY, List.of(MemoryVisibility.ENTITY.value()));
    final StringBuilder query = new StringBuilder("{\"bool\":{\"filter\":[");
    appendFilterMustClauses(query, filters, parameters.queryFilter());
    query
        .append(",{\"exists\":{\"field\":\"")
        .append(ContextMemoryIndex.FIELD_ANCHOR_ID)
        .append("\"}}");
    if (!parameters.skipsSearchPolicy() && !nullOrEmpty(rbacFilterJson)) {
      query.append(',').append(rbacFilterJson);
    }
    query
        .append("],\"must_not\":[")
        .append(termClause(ContextMemoryIndex.FIELD_ANCHOR_ID, ContextMemoryIndex.UNANCHORED))
        .append("]}}");
    return readObject(query.toString());
  }

  /**
   * Appends the non-scoring security {@code filter} clauses: context-memory visibility first (index
   * 0) followed by the compiled RBAC policy filter when present.
   */
  private static void appendSecurityFilters(
      StringBuilder sb,
      VectorSearchParameters parameters,
      Set<String> readableAnchorIds,
      String rbacFilterJson) {
    SubjectContext subjectContext = parameters.subjectContext();
    boolean enforceVisibility = MEMORY_VISIBILITY.isVisibilityEnforced(subjectContext);
    // A sibling `filter` array rather than another `must` entry: security constraints must not
    // contribute to the relevance score, and keeping them out of `must` preserves caller filters.
    sb.append(",\"filter\":[{\"bool\":{\"should\":[");
    // Branch 1: anything governed by neither rule.
    sb.append("{\"bool\":{\"must_not\":[{\"terms\":{\"")
        .append(ContextMemorySearchVisibility.FIELD_ENTITY_TYPE)
        .append("\":[\"")
        .append(escape(Entity.CONTEXT_MEMORY))
        .append("\",\"")
        .append(escape(Entity.CONTEXT_FILE))
        .append("\"]}}]}}");
    // Branch 2: a context memory this subject may see.
    sb.append(",{\"bool\":{\"must\":[")
        .append(termClause(ContextMemorySearchVisibility.FIELD_ENTITY_TYPE, Entity.CONTEXT_MEMORY))
        .append(',');
    if (!MEMORY_VISIBILITY.isSubjectResolvable(subjectContext) || enforceVisibility) {
      appendVisibleToUserClause(
          sb, enforceVisibility ? subjectContext : null, true, readableAnchorIds);
      sb.append(',');
    }
    sb.append(termClause(ContextMemoryIndex.FIELD_STATUS, EntityStatus.APPROVED.value()));
    sb.append("]}}");
    // Branch 3: a context file this subject may see. A file with no visibility stamped is not
    // restricted — unlike a memory, which is written with one — so it gets its own branch.
    sb.append(",{\"bool\":{\"must\":[")
        .append(termClause(ContextMemorySearchVisibility.FIELD_ENTITY_TYPE, Entity.CONTEXT_FILE));
    if (!MEMORY_VISIBILITY.isSubjectResolvable(subjectContext) || enforceVisibility) {
      sb.append(",{\"bool\":{\"should\":[{\"bool\":{\"must_not\":[{\"exists\":{\"field\":\"")
          .append(ContextMemorySearchVisibility.FIELD_VISIBILITY)
          .append("\"}}]}},");
      appendVisibleToUserClause(sb, enforceVisibility ? subjectContext : null, false, Set.of());
      sb.append("]}}");
    }
    sb.append("]}}");
    // Branch 4, last so the others keep their place: the subject's own pending memories, asked for.
    List<ContextMemoryStatus> ownerStatuses =
        ContextMemorySearchVisibility.ownerStatuses(parameters.filters());
    if (MEMORY_VISIBILITY.isSubjectResolvable(subjectContext) && !ownerStatuses.isEmpty()) {
      appendOwnMemoriesInBranch(sb, subjectContext.user(), ownerStatuses);
    }
    sb.append("]}}");
    if (!parameters.skipsSearchPolicy() && !nullOrEmpty(rbacFilterJson)) {
      // Fail closed on chunk docs written before CHUNK_DOC_VERSION carried the full RBAC field set
      // (policyTags, domains.{id,fullyQualifiedName}, owners.type, reviewers.id, service.id):
      // admit only v9+ chunks or entity-index docs (which carry id.keyword and have no docVersion).
      sb.append(',').append(rbacFilterJson);
      sb.append(",{\"bool\":{\"should\":[{\"range\":{\"docVersion\":{\"gte\":")
          .append(VectorDocBuilder.MIN_RBAC_CHUNK_DOC_VERSION)
          .append(
              "}}},{\"bool\":{\"must\":[{\"exists\":{\"field\":\"id.keyword\"}}],"
                  + "\"must_not\":[{\"exists\":{\"field\":\"docVersion\"}}]}}]}}");
    }
    sb.append(']');
  }

  /**
   * Mirrors {@code ContextMemorySearchVisibility#buildVisibleMemoryClause} when {@code allowPublic},
   * and the inner clause of its {@code buildVisibleFileClause} otherwise.
   */
  private static void appendVisibleToUserClause(
      StringBuilder sb,
      SubjectContext subjectContext,
      boolean allowPublic,
      Set<String> readableAnchorIds) {
    // This clause excludes unstamped memories until Search Reindex restamps them; the file wrapper
    // above separately admits unstamped files because those predate document sharing.
    sb.append("{\"bool\":{\"should\":[");
    if (allowPublic) {
      sb.append("{\"bool\":{\"must\":[");
      appendEntityOrPublic(sb);
      sb.append(',')
          .append(termClause(ContextMemoryIndex.FIELD_ANCHOR_ID, ContextMemoryIndex.UNANCHORED))
          .append("]}}");
    } else {
      sb.append(
          termClause(
              ContextMemorySearchVisibility.FIELD_VISIBILITY, MemoryVisibility.ENTITY.value()));
    }
    if (subjectContext != null) {
      User user = subjectContext.user();
      sb.append(',');
      appendOwnedBy(sb, user);
      sb.append(",{\"bool\":{\"must\":[")
          .append(
              termClause(
                  ContextMemorySearchVisibility.FIELD_VISIBILITY, MemoryVisibility.SHARED.value()))
          .append(',');
      appendFlat(
          sb,
          ContextMemorySearchVisibility.FIELD_SHARED_WITH_IDS,
          ContextMemorySearchVisibility.sharedPrincipalIds(user));
      sb.append("]}}");
      if (allowPublic && !readableAnchorIds.isEmpty()) {
        sb.append(',');
        appendAnchoredToClause(sb, readableAnchorIds);
      }
    }
    sb.append("]}}");
  }

  /** Mirrors {@code ContextMemorySearchVisibility#withOwnMemoriesIn}, as a branch of its own. */
  private static void appendOwnMemoriesInBranch(
      StringBuilder sb, User user, List<ContextMemoryStatus> ownerStatuses) {
    sb.append(",{\"bool\":{\"must\":[")
        .append(termClause(ContextMemorySearchVisibility.FIELD_ENTITY_TYPE, Entity.CONTEXT_MEMORY))
        .append(',');
    appendOwnedBy(sb, user);
    sb.append(',');
    appendFlat(
        sb,
        ContextMemoryIndex.FIELD_STATUS,
        ownerStatuses.stream().map(ContextMemoryStatus::value).toList());
    sb.append("]}}");
  }

  /**
   * ignore_unmapped mirrors QueryBuilderFactory#nestedQuery, and is not optional: a KNN query spans
   * an alias of many indices, and OpenSearch fails the whole request with a 400 if any of them does
   * not map `owners` as nested. Without it a single such index breaks search outright for every
   * caller whose query carries an owner clause.
   */
  private static void appendOwnedBy(StringBuilder sb, User user) {
    sb.append("{\"nested\":{\"path\":\"")
        .append(ContextMemorySearchVisibility.FIELD_OWNERS)
        .append("\",\"ignore_unmapped\":true,\"query\":")
        .append(termClause(ContextMemorySearchVisibility.FIELD_OWNERS_ID, user.getId().toString()))
        .append("}}");
  }

  /** Mirrors {@code ContextMemorySearchVisibility#anchoredToClause}. */
  private static void appendAnchoredToClause(StringBuilder sb, Set<String> readableAnchorIds) {
    sb.append("{\"bool\":{\"must\":[");
    appendEntityOrPublic(sb);
    sb.append(",{\"terms\":{\"").append(ContextMemoryIndex.FIELD_ANCHOR_ID).append("\":[");
    String separator = "";
    for (String anchorId : readableAnchorIds.stream().sorted().toList()) {
      sb.append(separator).append('"').append(escape(anchorId)).append('"');
      separator = ",";
    }
    sb.append("]}}]}}");
  }

  /** Mirrors {@code ContextMemorySearchVisibility#entityOrPublicClause}. */
  private static void appendEntityOrPublic(StringBuilder sb) {
    sb.append("{\"bool\":{\"should\":[")
        .append(
            termClause(
                ContextMemorySearchVisibility.FIELD_VISIBILITY, MemoryVisibility.ENTITY.value()))
        .append(',')
        .append(
            termClause(
                ContextMemorySearchVisibility.FIELD_VISIBILITY, MemoryVisibility.PUBLIC.value()))
        .append("]}}");
  }

  private static String termClause(String field, String value) {
    return "{\"term\":{\"" + field + "\":\"" + escape(value) + "\"}}";
  }

  private static void appendFilterMustClauses(StringBuilder sb, Map<String, List<String>> filters) {
    appendFilterMustClauses(sb, filters, null);
  }

  private static void appendFilterMustClauses(
      StringBuilder sb, Map<String, List<String>> filters, String queryFilter) {
    // Keep Context Memory request filters in sync with
    // VectorSearchMemoryAccess.matchesMemoryFilters.
    sb.append("{\"term\":{\"deleted\":false}}");
    Map<String, List<String>> safeFilters = filters == null ? Map.of() : filters;
    for (var e : safeFilters.entrySet()) {
      String field = e.getKey();
      List<String> values = e.getValue();
      if (values == null || values.isEmpty()) continue;
      if (field.startsWith("customProperties.")) {
        sb.append(',');
        appendCustomPropertiesFilter(sb, field, values);
      } else {
        switch (field) {
          case "owners" -> {
            sb.append(',');
            appendOwnersFilter(sb, values);
          }
          case "tags" -> {
            sb.append(',');
            appendFlat(sb, "tags.tagFQN", values);
          }
          case "domains" -> {
            sb.append(',');
            appendFlat(sb, "domains.name", values);
          }
          case "dataProducts" -> {
            sb.append(',');
            appendFlat(sb, "dataProducts.name", values);
          }
          case "tier" -> {
            sb.append(',');
            appendFlat(sb, "tier.tagFQN", values);
          }
          case "certification" -> {
            sb.append(',');
            appendFlat(sb, "certification.tagLabel.tagFQN", values);
          }
          case "entityType" -> {
            sb.append(',');
            appendFlat(sb, "entityType", values);
          }
          case "serviceType" -> {
            sb.append(',');
            appendFlat(sb, "serviceType", values);
          }
          case "service" -> {
            sb.append(',');
            appendFlatOr(sb, "service.name", "service.displayName", values);
          }
          case "database" -> {
            sb.append(',');
            appendFlatOr(sb, "database.name", "database.displayName", values);
          }
          case "databaseSchema" -> {
            sb.append(',');
            appendFlat(sb, "databaseSchema.name", values);
          }
            // Existence filter on top-level description; relies on VectorDocBuilder omitting blank
            // descriptions (ADR:2026-12-24-vector-search-description-existence-filter).
          case Entity.FIELD_DESCRIPTION -> {
            sb.append(',');
            appendFlat(sb, Entity.FIELD_DESCRIPTION, values);
          }
          case ContextMemoryAnchorPins.PINNED_ANCHOR_FILTER -> {
            sb.append(',');
            appendFlat(sb, ContextMemoryAnchorPins.FIELD_PRIMARY_ENTITY_ID, values);
          }
          case "parentId" -> {
            sb.append(',');
            appendFlat(sb, "parentId", values);
          }
            // Context memory facets: the Company Context tools scope their search to
            // file-extracted,
            // shared knowledge pills, and an unrecognised key here is dropped silently — which
            // would
            // widen those searches to every memory the caller can see.
          case "sourceType" -> {
            sb.append(',');
            appendFlat(sb, "sourceType", values);
          }
          case "visibility" -> {
            sb.append(',');
            appendFlat(sb, ContextMemorySearchVisibility.FIELD_VISIBILITY, values);
          }
          case ContextMemoryIndex.FIELD_STATUS -> {
            sb.append(',');
            appendFlat(sb, ContextMemoryIndex.FIELD_STATUS, values);
          }
            // A user's own memories by kind: Collate's per-question recall asks for the
            // UserGlobal, non-Preference, unpinned ones its preference block does not carry.
            // Dropped here, a Preference would reach that recall through the semantic leg alone.
          case ContextMemoryIndex.FIELD_MEMORY_SCOPE -> {
            sb.append(',');
            appendFlat(sb, ContextMemoryIndex.FIELD_MEMORY_SCOPE, values);
          }
          case ContextMemoryIndex.FIELD_MEMORY_TYPE -> {
            sb.append(',');
            appendFlat(sb, ContextMemoryIndex.FIELD_MEMORY_TYPE, values);
          }
          case ContextMemoryIndex.FIELD_PINNED -> {
            sb.append(',');
            appendFlat(sb, ContextMemoryIndex.FIELD_PINNED, values);
          }
            // Metric facets: semantic_search returns these on every metric result, so a caller
            // that sees "granularity": "MONTH" will reasonably filter by it.
          case "metricType" -> {
            sb.append(',');
            appendFlat(sb, "metricType", values);
          }
          case "granularity" -> {
            sb.append(',');
            appendFlat(sb, "granularity", values);
          }
            // Matches the raw enum or the custom text, because a metric whose unit is OTHER
            // displays its customUnitOfMeasurement ("basis points") and a caller will filter by
            // what they saw. Accepting only the stored enum would match nothing, silently.
          case "unitOfMeasurement" -> {
            sb.append(',');
            appendFlatOr(sb, "unitOfMeasurement", "customUnitOfMeasurement", values);
          }
          default -> LOG.debug("Ignoring unrecognized filter key: {}", field);
        }
      }
    }
    appendQueryFilter(sb, queryFilter);
  }

  private static void appendQueryFilter(StringBuilder sb, String queryFilter) {
    if (nullOrEmpty(queryFilter)) {
      return;
    }
    JsonNode root = JsonUtils.readTree(queryFilter);
    JsonNode query = root != null && root.has("query") ? root.get("query") : root;
    if (query == null || !query.isObject() || query.isEmpty()) {
      throw new IllegalArgumentException("Vector queryFilter must contain a query object");
    }
    sb.append(',').append(JsonUtils.pojoToJson(query));
  }

  private static void appendFlat(StringBuilder sb, String field, List<String> vals) {
    if (vals.size() == 1) {
      appendOneFlat(sb, field, vals.get(0));
    } else {
      boolean allNormal = vals.stream().noneMatch(v -> v.equals(ANY) || v.equals(NONE));
      if (allNormal) {
        sb.append("{\"terms\":{\"").append(field).append("\":[");
        for (int i = 0; i < vals.size(); i++) {
          if (i > 0) sb.append(',');
          sb.append('"').append(escape(vals.get(i))).append('"');
        }
        sb.append("]}}");
      } else {
        sb.append("{\"bool\":{\"should\":[");
        boolean first = true;
        for (String v : vals) {
          if (!first) sb.append(',');
          first = false;
          appendOneFlat(sb, field, v);
        }
        sb.append("]}}");
      }
    }
  }

  private static void appendOneFlat(StringBuilder sb, String field, String val) {
    switch (val) {
      case ANY -> sb.append("{\"exists\":{\"field\":\"").append(field).append("\"}}");
      case NONE -> sb.append("{\"bool\":{\"must_not\":{\"exists\":{\"field\":\"")
          .append(field)
          .append("\"}}}}");
      default -> sb.append("{\"term\":{\"")
          .append(field)
          .append("\":\"")
          .append(escape(val))
          .append("\"}}");
    }
  }

  static boolean matchesFlatFilter(List<String> requested, String currentValue) {
    return nullOrEmpty(requested)
        || (currentValue == null
            ? requested.contains(NONE)
            : requested.contains(ANY) || requested.contains(currentValue));
  }

  private static void appendFlatOr(
      StringBuilder sb, String nameField, String displayNameField, List<String> vals) {
    sb.append("{\"bool\":{\"should\":[");
    boolean first = true;
    for (String v : vals) {
      if (!first) sb.append(',');
      first = false;
      if (ANY.equals(v) || NONE.equals(v)) {
        appendOneFlat(sb, nameField, v);
      } else {
        sb.append("{\"bool\":{\"should\":[");
        sb.append("{\"term\":{\"")
            .append(nameField)
            .append("\":\"")
            .append(escape(v))
            .append("\"}},");
        sb.append("{\"term\":{\"")
            .append(displayNameField)
            .append("\":\"")
            .append(escape(v))
            .append("\"}}");
        sb.append("]}}");
      }
    }
    sb.append("]}}");
  }

  public static String escape(String s) {
    return s.replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "\\r")
        .replace("\t", "\\t")
        .replace("\b", "\\b")
        .replace("\f", "\\f");
  }

  public static void appendCustomPropertiesFilter(
      StringBuilder sb, String field, List<String> vals) {
    if (nullOrEmpty(vals)) {
      return;
    }
    if (!field.startsWith("customProperties.")) {
      throw new IllegalArgumentException("field must start with 'customProperties.': " + field);
    }
    String propName = field.substring("customProperties.".length());

    // customPropertiesTyped is a nested field; each entry has a "name" keyword and typed value
    // sub-fields. Build a nested query that matches on name + value across all value sub-fields.
    sb.append("{\"bool\":{\"should\":[");
    for (int i = 0; i < vals.size(); i++) {
      if (i > 0) sb.append(',');
      String val = escape(vals.get(i));
      sb.append("{\"nested\":{\"path\":\"customPropertiesTyped\",\"query\":{\"bool\":{\"must\":[")
          .append("{\"term\":{\"customPropertiesTyped.name\":\"")
          .append(escape(propName))
          .append("\"}},")
          .append("{\"bool\":{\"should\":[")
          .append("{\"term\":{\"customPropertiesTyped.stringValue\":\"")
          .append(val)
          .append("\"}},")
          .append("{\"term\":{\"customPropertiesTyped.refFqn\":\"")
          .append(val)
          .append("\"}},")
          .append("{\"term\":{\"customPropertiesTyped.refName\":\"")
          .append(val)
          .append("\"}},")
          .append("{\"match\":{\"customPropertiesTyped.textValue\":\"")
          .append(val)
          .append("\"}}")
          .append("]}}")
          .append("]}}}}");
    }
    sb.append("]}}");
  }

  private static void appendOwnersFilter(StringBuilder sb, List<String> vals) {
    final String path = "owners";
    final String field = "owners.name";

    // case: no owner (__NONE__)
    if (vals.size() == 1 && NONE.equals(vals.get(0))) {
      sb.append("{\"bool\":{\"must_not\":{")
          .append("\"nested\":{\"path\":\"")
          .append(path)
          .append("\",\"query\":{\"exists\":{\"field\":\"")
          .append(field)
          .append("\"}}}")
          .append("}}}");
      return;
    }

    // Mix of values, allows for combination of OR conditions
    sb.append("{\"bool\":{\"should\":[");
    boolean first = true;

    for (String v : vals) {
      if (!first) sb.append(',');
      first = false;

      if (ANY.equals(v)) {
        // case: any owner
        sb.append("{\"nested\":{\"path\":\"")
            .append(path)
            .append("\",\"query\":{\"exists\":{\"field\":\"")
            .append(field)
            .append("\"}}}}");
      } else if (NONE.equals(v)) {
        // no owners at all
        sb.append("{\"bool\":{\"must_not\":{")
            .append("\"nested\":{\"path\":\"")
            .append(path)
            .append("\",\"query\":{\"exists\":{\"field\":\"")
            .append(field)
            .append("\"}}}")
            .append("}}}");
      } else {
        // case: specific owner name
        sb.append("{\"nested\":{\"path\":\"")
            .append(path)
            .append("\",\"query\":")
            .append("{\"term\":{\"")
            .append(field)
            .append("\":\"")
            .append(escape(v))
            .append("\"}}}}");
      }
    }

    sb.append("]}}");
  }
}
