package org.openmetadata.mcp.tools;

import com.google.common.annotations.VisibleForTesting;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.mcp.util.McpParams;
import org.openmetadata.mcp.util.McpResponseTrim;
import org.openmetadata.mcp.util.ResponseBudget;
import org.openmetadata.mcp.util.VectorPagingContract;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.jdbi3.MetricRepository;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.search.vector.VectorIndexService;
import org.openmetadata.service.search.vector.VectorSearchParameters;
import org.openmetadata.service.search.vector.utils.DTOs.VectorSearchResponse;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.auth.CatalogSecurityContext;

@Slf4j
public class SemanticSearchTool implements McpTool {

  private static final int DEFAULT_SIZE = 10;
  private static final int MAX_SIZE = 50;
  private static final int DEFAULT_K = 100;
  private static final int MAX_K = 10_000;
  private static final double DEFAULT_THRESHOLD = 0.0;

  /**
   * Every filter key {@code VectorSearchQueryBuilder} understands. A key belongs under
   * {@code filters} and nowhere else, and a key outside this set would be dropped with nothing but a
   * debug log — so both mistakes are rejected instead, per {@link #validateParams}. Keep in step
   * with the switch in {@code VectorSearchQueryBuilder.appendFilterMustClauses}.
   */
  private static final List<String> FILTER_FIELDS =
      List.of(
          "entityType",
          "service",
          "serviceType",
          "tags",
          "owners",
          "domains",
          "tier",
          "certification",
          "database",
          "databaseSchema",
          "primaryEntityId",
          "parentId",
          "metricType",
          "granularity",
          "unitOfMeasurement");

  /** Filter keys of the form {@code customProperties.<name>}, matched by prefix. */
  private static final String CUSTOM_PROPERTIES_PREFIX = "customProperties.";

  /** Sentinel unit meaning "see customUnitOfMeasurement" rather than a unit in its own right. */
  private static final String UNIT_OF_MEASUREMENT_OTHER = "OTHER";

  private static final int MAX_COLUMN_NAMES = 60;
  private static final String METRIC_HIERARCHY_FIELDS = "parent,childrenCount,metricGroup";
  private final PersonaSearchScope.Provider personaSearchScopeProvider;
  private final HitVisibility hitVisibility;
  private final MetricHierarchy metricHierarchy;

  /** Whether the caller may view the entity a search hit belongs to. */
  @FunctionalInterface
  interface HitVisibility {
    boolean isViewable(
        Authorizer authorizer, CatalogSecurityContext securityContext, Map<String, Object> hit);
  }

  /**
   * The named metrics with their parent, children count and group loaded as the caller may read
   * them: a parent or group they may not view is left out and only the variants they may view are
   * counted.
   */
  @FunctionalInterface
  interface MetricHierarchy {
    List<Metric> load(
        List<String> metricNames, Authorizer authorizer, CatalogSecurityContext securityContext);
  }

  public SemanticSearchTool() {
    this(PersonaSearchScope::resolve);
  }

  @VisibleForTesting
  SemanticSearchTool(PersonaSearchScope.Provider personaSearchScopeProvider) {
    this(personaSearchScopeProvider, SemanticSearchTool::isViewable);
  }

  @VisibleForTesting
  SemanticSearchTool(
      PersonaSearchScope.Provider personaSearchScopeProvider, HitVisibility hitVisibility) {
    this(personaSearchScopeProvider, hitVisibility, SemanticSearchTool::loadMetricHierarchy);
  }

  @VisibleForTesting
  SemanticSearchTool(
      PersonaSearchScope.Provider personaSearchScopeProvider,
      HitVisibility hitVisibility,
      MetricHierarchy metricHierarchy) {
    this.personaSearchScopeProvider = personaSearchScopeProvider;
    this.hitVisibility = hitVisibility;
    this.metricHierarchy = metricHierarchy;
  }

  @Override
  public Map<String, Object> execute(
      Authorizer authorizer, CatalogSecurityContext securityContext, Map<String, Object> params)
      throws IOException {
    LOG.info("Executing semanticSearch with params: {}", params);

    String query = (String) params.get("query");
    String paramError = validateParams(query, params);
    if (paramError != null) {
      Map<String, Object> rejected = errorResponse(paramError);
      rejected.put(McpResponseTrim.STATUS_CODE_KEY, Response.Status.BAD_REQUEST.getStatusCode());
      return rejected;
    }

    if (!Entity.getSearchRepository().isVectorEmbeddingEnabled()) {
      return errorResponse(
          "Semantic search is not enabled. Configure vector embeddings in the OpenMetadata server settings.");
    }

    VectorIndexService vectorService = Entity.getSearchRepository().getVectorIndexService();
    if (vectorService == null) {
      return errorResponse("Vector search service is not initialized");
    }

    int size = McpParams.getInt(params, "size", DEFAULT_SIZE);
    size = Math.min(Math.max(size, 1), MAX_SIZE);

    int from = McpParams.getInt(params, "from", 0);
    from = Math.max(from, 0);
    from = VectorPagingContract.cursorOffsetOrDefault(params, from);

    int k = McpParams.getInt(params, "k", DEFAULT_K);
    k = Math.min(Math.max(k, 1), MAX_K);

    double threshold = McpParams.getDouble(params, "threshold", DEFAULT_THRESHOLD);
    threshold = Math.min(Math.max(threshold, 0.0), 1.0);

    Map<String, List<String>> filters = parseFilters(params);
    Optional<PersonaSearchScope> personaScope = personaSearchScope(securityContext, params);
    VectorSearchParameters searchParameters =
        new VectorSearchParameters(
            query,
            filters,
            size,
            from,
            k,
            threshold,
            null,
            null,
            personaScope.map(PersonaSearchScope::queryFilter).orElse(null));

    try {
      VectorSearchResponse response =
          search(vectorService, searchParameters, personaScope.isPresent());
      Map<String, Object> result =
          buildResponse(
              query,
              response,
              size,
              from,
              hit -> hitVisibility.isViewable(authorizer, securityContext, hit),
              names -> metricHierarchy.load(names, authorizer, securityContext));
      personaScope.ifPresent(scope -> scope.annotate(result));
      return result;
    } catch (Exception e) {
      LOG.error("Semantic search failed: {}", e.getMessage(), e);
      return errorResponse(failureMessage(e));
    }
  }

  private Optional<PersonaSearchScope> personaSearchScope(
      CatalogSecurityContext securityContext, Map<String, Object> params) {
    return McpParams.getBoolean(params, "ignorePersonaScope", false)
        ? Optional.empty()
        : personaSearchScopeProvider.resolve(securityContext);
  }

  private static VectorSearchResponse search(
      VectorIndexService vectorService,
      VectorSearchParameters parameters,
      boolean personaScopeApplied) {
    if (!personaScopeApplied) {
      return vectorService.search(
          parameters.query(),
          parameters.filters(),
          parameters.size(),
          parameters.from(),
          parameters.k(),
          parameters.threshold());
    }
    return vectorService.search(parameters);
  }

  /**
   * Rejects the two ways a filter used to be discarded in silence: passed at the top level instead
   * of under {@code filters}, or named something the query builder does not understand. Either way
   * the caller got an unfiltered search back with no indication their filter had done nothing — a
   * wrong answer that looks like a right one.
   *
   * @return the error message, or {@code null} when the parameters are usable
   */
  private static String validateParams(String query, Map<String, Object> params) {
    String error = null;
    if (query == null || query.isBlank()) {
      error = "'query' parameter is required";
    } else {
      error = misplacedFilterError(params);
      if (error == null) {
        error = unknownFilterError(params);
      }
    }
    return error;
  }

  private static String misplacedFilterError(Map<String, Object> params) {
    String misplaced = FILTER_FIELDS.stream().filter(params::containsKey).findFirst().orElse(null);
    return misplaced == null
        ? null
        : String.format(
            "'%s' is a filter and must be nested under 'filters' as an array, "
                + "for example: {\"query\": \"...\", \"filters\": {\"%s\": [\"value\"]}}",
            misplaced, misplaced);
  }

  private static String unknownFilterError(Map<String, Object> params) {
    String unknown =
        parseFilters(params).keySet().stream()
            .filter(key -> !isSupportedFilter(key))
            .findFirst()
            .orElse(null);
    return unknown == null
        ? null
        : String.format(
            "'%s' is not a supported filter field. Supported fields: %s, "
                + "or 'customProperties.<name>'.",
            unknown, String.join(", ", FILTER_FIELDS));
  }

  private static boolean isSupportedFilter(String key) {
    return FILTER_FIELDS.contains(key) || key.startsWith(CUSTOM_PROPERTIES_PREFIX);
  }

  @Override
  public Map<String, Object> execute(
      Authorizer authorizer,
      Limits limits,
      CatalogSecurityContext securityContext,
      Map<String, Object> params) {
    throw new UnsupportedOperationException(
        "SemanticSearchTool does not support limits enforcement.");
  }

  /**
   * Vector search indexes every entity and applies no access policy of its own, so results the
   * caller may not view are dropped before anything is counted: {@code returnedCount}, {@code
   * totalFound} and every message describe only what the caller sees. The cursor alone counts the
   * dropped hits, so the next page starts after them instead of handing them back.
   */
  private Map<String, Object> buildResponse(
      String query,
      VectorSearchResponse response,
      int requestedSize,
      int from,
      Predicate<Map<String, Object>> isViewable,
      Function<List<String>, List<Metric>> hierarchyFor) {
    Map<String, Object> result = new HashMap<>();
    result.put("query", query);
    result.put("tookMillis", response.getTookMillis());

    if (response.getHits() == null || response.getHits().isEmpty()) {
      result.put("results", Collections.emptyList());
      result.put("totalFound", 0);
      result.put("returnedCount", 0);
      result.put("message", "No results found for semantic search");
      return result;
    }

    List<Map<String, Object>> ranked = collapseByParent(response.getHits());
    List<ViewableHit> viewable = viewableHits(ranked, isViewable);
    List<Map<String, Object>> cleanedResults = viewable.stream().map(ViewableHit::hit).toList();
    attachMetricHierarchy(cleanedResults, hierarchyFor);

    result.put("results", cleanedResults);
    result.put("returnedCount", cleanedResults.size());
    result.put(
        "usage",
        "To get full details for any result, call get_entity_details with the result's exact 'entityType' and 'fullyQualifiedName' values.");

    fitResultsToBudget(result, cleanedResults);
    int consumed = consumedThrough(ranked.size(), viewable, returnedCount(result));
    VectorPagingContract.attach(
        result,
        new VectorPagingContract.Window(from, ranked.size(), consumed, requestedSize),
        response,
        "Showing %d results. Pass 'nextCursor' to fetch the next page, or refine your query. "
            + "Adjust 'threshold' to filter by similarity score.");
    addParentTotal(result, from);
    return result;
  }

  /**
   * The vector index carries no metric hierarchy, so a parent metric and its variants came back as
   * unrelated hits. It is read from the entity store, in the shape search_metadata returns: a chunk
   * is rewritten only when its embedded text changes, so a count kept there would go stale.
   */
  private static void attachMetricHierarchy(
      List<Map<String, Object>> hits, Function<List<String>, List<Metric>> hierarchyFor) {
    List<Map<String, Object>> metricHits =
        hits.stream().filter(SemanticSearchTool::isMetricHit).toList();
    if (!metricHits.isEmpty()) {
      Map<String, Metric> byName =
          hierarchyFor.apply(metricHits.stream().map(SemanticSearchTool::fqnOf).toList()).stream()
              .collect(Collectors.toMap(Metric::getFullyQualifiedName, Function.identity()));
      metricHits.forEach(hit -> putHierarchy(hit, byName.get(fqnOf(hit))));
    }
  }

  private static List<Metric> loadMetricHierarchy(
      List<String> metricNames, Authorizer authorizer, CatalogSecurityContext securityContext) {
    MetricRepository repository = (MetricRepository) Entity.getEntityRepository(Entity.METRIC);
    return MetricRelationVisibility.visibleTo(
        repository.getByNames(
            null, metricNames, repository.getFields(METRIC_HIERARCHY_FIELDS), Include.NON_DELETED),
        authorizer,
        securityContext);
  }

  private static boolean isMetricHit(Map<String, Object> hit) {
    return Entity.METRIC.equals(hit.get("entityType")) && hit.get("fullyQualifiedName") != null;
  }

  private static String fqnOf(Map<String, Object> hit) {
    return hit.get("fullyQualifiedName").toString();
  }

  private static void putHierarchy(Map<String, Object> hit, Metric metric) {
    if (metric != null) {
      putReference(hit, "parent", metric.getParent());
      hit.put("childrenCount", metric.getChildrenCount());
      putReference(hit, "metricGroup", metric.getMetricGroup());
    }
  }

  private static void putReference(Map<String, Object> hit, String key, EntityReference reference) {
    if (reference != null) {
      hit.put(key, McpResponseTrim.slimRef(JsonUtils.getMap(reference)));
    }
  }

  /** A hit the caller may view, with its position among every hit the page ranked. */
  @VisibleForTesting
  record ViewableHit(Map<String, Object> hit, int rank) {}

  private static List<ViewableHit> viewableHits(
      List<Map<String, Object>> ranked, Predicate<Map<String, Object>> isViewable) {
    List<ViewableHit> viewable = new ArrayList<>();
    for (int rank = 0; rank < ranked.size(); rank++) {
      if (isViewable.test(ranked.get(rank))) {
        viewable.add(new ViewableHit(ranked.get(rank), rank));
      }
    }
    return viewable;
  }

  /**
   * Ranked hits this page used up: all of them, unless the response budget kept fewer viewable hits
   * than there were - then the ones up to the last viewable hit kept, the dropped hits before it
   * included.
   */
  @VisibleForTesting
  static int consumedThrough(int rankedCount, List<ViewableHit> viewable, int kept) {
    int consumed = rankedCount;
    if (kept < viewable.size()) {
      consumed = kept == 0 ? 0 : viewable.get(kept - 1).rank() + 1;
    }
    return consumed;
  }

  private static int returnedCount(Map<String, Object> result) {
    return result.get("returnedCount") instanceof Number number ? number.intValue() : 0;
  }

  private static boolean isViewable(
      Authorizer authorizer, CatalogSecurityContext securityContext, Map<String, Object> hit) {
    EntityReference entity =
        new EntityReference()
            .withType(Objects.toString(hit.get("entityType"), null))
            .withId(uuidOrNull(hit.get("parentId")))
            .withFullyQualifiedName(Objects.toString(hit.get("fullyQualifiedName"), null));
    return new ViewPermissionFilter(authorizer).canView(securityContext, entity);
  }

  private static UUID uuidOrNull(Object value) {
    UUID id = null;
    if (value != null) {
      try {
        id = UUID.fromString(value.toString());
      } catch (IllegalArgumentException e) {
        LOG.debug("Search hit carries a parentId that is not a UUID: {}", value);
      }
    }
    return id;
  }

  /**
   * Publishes {@code totalFound} in the same unit as everything else here: entities.
   *
   * <p>{@code VectorSearchResponse.totalHits} counts chunks, not entities - the vector service
   * indexes several chunks per entity - while {@code results}, {@code returnedCount}, {@code size},
   * {@code from} and {@code nextCursor} all count parents. Reporting it made eight matching tables
   * read as {@code totalFound: 96}.
   *
   * <p>So report what is known: once paging stops, {@code from + returnedCount} is exact. While it
   * continues, the same figure is a lower bound and is labelled as one. {@code from} is the cursor
   * position, so for a caller who cannot view every hit it still holds the ones dropped on earlier
   * pages - which the cursor already reveals - but never those dropped from this one.
   */
  @VisibleForTesting
  static void addParentTotal(Map<String, Object> result, int from) {
    int returned = returnedCount(result);
    result.put("totalFound", from + returned);
    if (Boolean.TRUE.equals(result.get(McpResponseTrim.HAS_MORE_KEY))) {
      result.put("totalFoundIsLowerBound", Boolean.TRUE);
      result.put(
          "totalFoundNote",
          "'totalFound' counts the entities seen so far, not the whole corpus - more exist. Page"
              + " with 'nextCursor' until 'hasMore' is absent to get the exact count.");
    }
  }

  /**
   * One result per entity, best-scoring chunk first.
   *
   * <p>The vector service pages by <em>parent entity</em> but returns every matching chunk of each
   * parent, ordered best-first. Since {@link #cleanHit} keeps only entity-level fields, the extra
   * chunks of one entity clean down to near-identical results — duplicate rows that burn response
   * budget and caller context while adding nothing. Worse, {@code nextCursor} advances by the number
   * of rows returned (see {@code VectorPagingContract}) while the service's {@code from} skips
   * parents, so any multi-chunk parent made page two skip entities entirely. Collapsing here makes
   * the returned count equal the parent count, which is what the cursor arithmetic assumes.
   */
  private List<Map<String, Object>> collapseByParent(List<Map<String, Object>> hits) {
    Map<String, Map<String, Object>> byParent = new LinkedHashMap<>();
    for (Map<String, Object> hit : hits) {
      byParent.computeIfAbsent(parentKey(hit), ignored -> cleanHit(hit));
    }
    return new ArrayList<>(byParent.values());
  }

  /**
   * Identity of the entity a hit belongs to. {@code parentId} is present on chunk docs and on
   * backfilled entity docs; the FQN and then the hit's own identity hash are fallbacks so a doc
   * missing both is never silently merged into another entity's result.
   */
  private static String parentKey(Map<String, Object> hit) {
    Object parentId = hit.get("parentId");
    Object fqn = hit.get("fullyQualifiedName");
    String key = parentId != null ? parentId.toString() : null;
    if (key == null) {
      key = fqn != null ? fqn.toString() : "hit:" + System.identityHashCode(hit);
    }
    return key;
  }

  /**
   * Ensures the response stays under the dispatch-level size cap by returning fewer <em>results</em>
   * (never mangling the ones kept), so semantic_search never falls through to the empty-stub nuke.
   * Uses {@link ResponseBudget} to fit results by measuring each result's real serialized size.
   */
  private static void fitResultsToBudget(
      Map<String, Object> result, List<Map<String, Object>> cleanedResults) {
    long overhead = overheadWithoutResults(result);
    int fit = ResponseBudget.fitCount(cleanedResults, overhead);
    if (fit < cleanedResults.size()) {
      List<Map<String, Object>> trimmed = new ArrayList<>(cleanedResults.subList(0, fit));
      result.put("results", trimmed);
      result.put("returnedCount", trimmed.size());
      result.put("hasMore", true);
      result.put(
          "message",
          String.format(
              "Returning %d of %d results to stay within the response size budget. "
                  + "Refine the query or lower 'size' for a smaller response.",
              trimmed.size(), cleanedResults.size()));
    }
  }

  private static long overheadWithoutResults(Map<String, Object> result) {
    Object savedResults = result.remove("results");
    long overhead = McpResponseTrim.serializedLength(result);
    result.put("results", savedResults);
    return overhead;
  }

  private Map<String, Object> cleanHit(Map<String, Object> hit) {
    Map<String, Object> cleaned = new HashMap<>();

    copyIfPresent(hit, cleaned, "parentId");
    copyIfPresent(hit, cleaned, "entityType");
    copyIfPresent(hit, cleaned, "fullyQualifiedName");
    copyIfPresent(hit, cleaned, "name");
    copyIfPresent(hit, cleaned, "displayName");
    copyIfPresent(hit, cleaned, "serviceType");
    copySlim(hit, cleaned, "service", McpResponseTrim::slimRef);
    copySlim(hit, cleaned, "database", McpResponseTrim::slimRef);
    copySlim(hit, cleaned, "databaseSchema", McpResponseTrim::slimRef);
    copySlim(hit, cleaned, "owners", McpResponseTrim::slimRefs);
    copySlim(hit, cleaned, "domains", McpResponseTrim::slimRefs);
    copySlim(hit, cleaned, "tier", McpResponseTrim::slimTag);
    copySlim(hit, cleaned, "tags", McpResponseTrim::slimTag);
    copyColumnNames(hit, cleaned);
    copySlim(
        hit,
        cleaned,
        "certification",
        value -> McpResponseTrim.slimCertification(value, System.currentTimeMillis()));
    // Metric facts: a metric summary without its expression, granularity, type and unit cannot be
    // told apart from a similarly named metric, which forced a per-result get_entity_details call.
    copyMetricExpression(hit, cleaned);
    copyIfPresent(hit, cleaned, "metricType");
    copyIfPresent(hit, cleaned, "granularity");
    copyIfPresent(hit, cleaned, "unitOfMeasurement");
    resolveCustomUnit(hit, cleaned);

    if (hit.containsKey("_score")) {
      cleaned.put("similarityScore", hit.get("_score"));
    }

    if (hit.containsKey("description")) {
      Object descObj = hit.get("description");
      cleaned.put(
          "description",
          descObj instanceof String desc ? McpResponseTrim.truncateDescription(desc) : descObj);
    }

    return cleaned;
  }

  /**
   * A metric's expression, capped for the summary.
   *
   * <p>The write-side cap in {@code VectorDocBuilder} only covers chunk docs. Entity documents are
   * members of the same {@code dataAssetEmbeddings} alias and carry the untruncated expression —
   * and on Elasticsearch, which has no chunk index, every hit is an entity document. A 30 KB SQL
   * body would then eat most of the response budget and crowd out the other results, so the read
   * side caps it too, exactly as {@code description} is capped on both sides.
   */
  private static void copyMetricExpression(Map<String, Object> hit, Map<String, Object> cleaned) {
    if (hit.get("metricExpression") instanceof Map<?, ?> expression) {
      cleaned.put("metricExpression", McpResponseTrim.cappedMetricExpression(expression));
    }
  }

  /**
   * A hit from an entity index carries the raw {@code OTHER} sentinel plus a separate
   * {@code customUnitOfMeasurement}, while a chunk doc already stores the resolved unit. Resolving
   * it here keeps the two doc types indistinguishable to the caller — "OTHER" on its own says
   * nothing about the metric.
   */
  private static void resolveCustomUnit(Map<String, Object> hit, Map<String, Object> cleaned) {
    Object customUnit = hit.get("customUnitOfMeasurement");
    if (UNIT_OF_MEASUREMENT_OTHER.equals(cleaned.get("unitOfMeasurement")) && customUnit != null) {
      cleaned.put("unitOfMeasurement", customUnit);
    }
  }

  /** Copies a field through a slimming function, skipping absent fields. */
  private void copySlim(
      Map<String, Object> hit,
      Map<String, Object> cleaned,
      String field,
      UnaryOperator<Object> slim) {
    Object value = hit.get(field);
    if (value != null) {
      cleaned.put(field, slim.apply(value));
    }
  }

  /**
   * Emits column <em>names</em> rather than full column objects, matching {@code search_metadata}.
   * Full {@code columns} was most of a 10-hit response - per-column descriptions that do not help
   * choose between assets. Names still answer "does this table have a customer_id column?", and
   * {@code get_entity_details} stays the way to get the detail.
   */
  private void copyColumnNames(Map<String, Object> hit, Map<String, Object> cleaned) {
    if (hit.get("columns") instanceof List<?> columns && !columns.isEmpty()) {
      List<Object> names =
          columns.stream()
              .map(column -> column instanceof Map<?, ?> map ? map.get("name") : column)
              .filter(Objects::nonNull)
              .toList();
      if (!names.isEmpty()) {
        putCappedColumnNames(cleaned, names);
      }
    }
  }

  /**
   * Caps the column-name list on a search hit.
   *
   * <p>One hit carrying ~1000 generated names pushed a response past the client's display budget and
   * cost the caller most of its results. Nobody picks an asset by its 900th column, so cap the list
   * and say when it was cut.
   */
  private static void putCappedColumnNames(Map<String, Object> cleaned, List<Object> names) {
    if (names.size() <= MAX_COLUMN_NAMES) {
      cleaned.put("columnNames", names);
    } else {
      cleaned.put("columnNames", names.subList(0, MAX_COLUMN_NAMES));
      cleaned.put("totalColumns", names.size());
      cleaned.put("columnNamesTruncated", Boolean.TRUE);
    }
  }

  private void copyIfPresent(Map<String, Object> source, Map<String, Object> target, String key) {
    if (source.containsKey(key)) {
      target.put(key, source.get(key));
    }
  }

  @SuppressWarnings("unchecked")
  private static Map<String, List<String>> parseFilters(Map<String, Object> params) {
    if (!params.containsKey("filters")) {
      return Collections.emptyMap();
    }

    Object filtersObj = params.get("filters");
    if (filtersObj instanceof Map) {
      Map<String, Object> rawFilters = (Map<String, Object>) filtersObj;
      Map<String, List<String>> filters = new HashMap<>();
      for (Map.Entry<String, Object> entry : rawFilters.entrySet()) {
        if (entry.getValue() instanceof List) {
          filters.put(entry.getKey(), (List<String>) entry.getValue());
        } else if (entry.getValue() instanceof String) {
          filters.put(entry.getKey(), List.of((String) entry.getValue()));
        }
      }
      return filters;
    }

    if (filtersObj instanceof String filterStr) {
      try {
        Map<String, Object> parsed = JsonUtils.readValue(filterStr, Map.class);
        Map<String, List<String>> filters = new HashMap<>();
        for (Map.Entry<String, Object> entry : parsed.entrySet()) {
          if (entry.getValue() instanceof List) {
            filters.put(entry.getKey(), (List<String>) entry.getValue());
          } else if (entry.getValue() instanceof String) {
            filters.put(entry.getKey(), List.of((String) entry.getValue()));
          }
        }
        return filters;
      } catch (Exception e) {
        LOG.warn("Failed to parse filters string: {}", filterStr, e);
      }
    }

    return Collections.emptyMap();
  }

  /**
   * Describes a failure as what it actually was.
   *
   * <p>This used to hardcode {@code serverFault = true} and tell every caller to stop using the
   * tool, so a bad {@code filters} value or an unparseable cursor was reported as a backend outage -
   * telling the caller its arguments were fine when they were the problem.
   */
  private static String failureMessage(Exception e) {
    boolean backendFault =
        DefaultToolContext.isServerFault(DefaultToolContext.resolveStatusCode(e));
    String advice =
        backendFault
            ? " Semantic search depends on an embedding backend; when it is unavailable, use"
                + " search_metadata with a queryFilter instead of retrying this tool."
            : " This is a problem with the arguments, not the backend - correct them and retry.";
    return "Semantic search failed: " + McpResponseTrim.summarizeFailure(e, backendFault) + advice;
  }

  private Map<String, Object> errorResponse(String message) {
    Map<String, Object> result = new HashMap<>();
    result.put("results", Collections.emptyList());
    result.put("totalFound", 0);
    result.put("returnedCount", 0);
    result.put("error", message);
    return result;
  }
}
