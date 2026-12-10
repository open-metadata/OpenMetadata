package org.openmetadata.mcp.tools;

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.type.MetadataOperation.VIEW_ALL;

import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.mcp.util.McpParams;
import org.openmetadata.mcp.util.McpResponseTrim;
import org.openmetadata.mcp.util.ResponseBudget;
import org.openmetadata.mcp.util.VectorPagingContract;
import org.openmetadata.schema.entity.context.ContextMemory;
import org.openmetadata.schema.entity.context.ContextMemorySourceType;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.schema.entity.context.MemoryVisibility;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.resources.context.ContextMemoryDocumentAccess;
import org.openmetadata.service.resources.context.ContextMemoryVisibility;
import org.openmetadata.service.search.vector.VectorIndexService;
import org.openmetadata.service.search.vector.VectorSearchParameters;
import org.openmetadata.service.search.vector.utils.DTOs.VectorSearchResponse;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.EntityTypeAccess;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.RowDecisionGate;
import org.openmetadata.service.util.FullyQualifiedName;

/** Reads approved file-extracted Company Context knowledge pills by question or by name. */
@Slf4j
public class CompanyContextTool implements McpTool {
  private static final int DEFAULT_SIZE = 10;
  private static final int MAX_SIZE = 50;
  private static final int DEFAULT_K = 100;
  private static final double DEFAULT_THRESHOLD = 0.0;

  private static final String QUERY_PARAM = "query";
  private static final String FQN_PARAM = "fqn";
  private static final String RESULTS_KEY = "results";
  private static final String RETURNED_COUNT_KEY = "returnedCount";

  private static final String NOT_A_SHARED_PILL_ERROR =
      "Requested entity is not a shared Company Context knowledge pill";
  private static final String PILL_FIELDS = "sourceFile,tags,domains";

  @Override
  public Map<String, Object> execute(
      Authorizer authorizer, CatalogSecurityContext securityContext, Map<String, Object> params)
      throws IOException {
    String query = CommonUtils.optString(params, QUERY_PARAM);
    String fqn = CommonUtils.optString(params, FQN_PARAM);
    // Scoped to the pill when the caller named one, so entity-level tag/owner/domain policies are
    // evaluated and not just the resource-type permission. A search checks each pill it returns.
    if (nullOrEmpty(fqn)) {
      EntityTypeAccess.authorizeSomeEntities(
          authorizer, securityContext, Entity.CONTEXT_MEMORY, VIEW_ALL);
    } else {
      authorizer.authorize(
          securityContext,
          new OperationContext(Entity.CONTEXT_MEMORY, VIEW_ALL),
          new ResourceContext<>(Entity.CONTEXT_MEMORY, null, FullyQualifiedName.quoteName(fqn)));
    }
    return route(query, fqn, params, new Caller(authorizer, securityContext));
  }

  /** Who asks, carried to the search so each pill it finds is checked for them. */
  private record Caller(Authorizer authorizer, CatalogSecurityContext securityContext) {}

  /** One of the two keys, never both - guessing which the caller meant would be a coin toss. */
  private static Map<String, Object> route(
      String query, String fqn, Map<String, Object> params, Caller caller) {
    boolean hasQuery = query != null && !query.isBlank();
    boolean hasFqn = fqn != null && !fqn.isBlank();
    Map<String, Object> result;
    if (hasQuery == hasFqn) {
      result =
          errorResponse(
              "Pass either 'query' to search knowledge pills or 'fqn' to read one by name, not"
                  + " both and not neither.",
              Response.Status.BAD_REQUEST);
    } else if (hasFqn) {
      result = lookupPill(fqn, caller.securityContext());
    } else {
      result = runSearch(query, params, caller);
    }
    return result;
  }

  // --- by name ----------------------------------------------------------------------------------

  private static Map<String, Object> lookupPill(
      String fqn, CatalogSecurityContext securityContext) {
    Map<String, Object> result;
    try {
      ContextMemory memory = fetchPill(fqn);
      result =
          isExposablePill(memory, securityContext)
              ? projectVisiblePill(memory, securityContext)
              : errorResponse(NOT_A_SHARED_PILL_ERROR, Response.Status.NOT_FOUND);
    } catch (EntityNotFoundException e) {
      result =
          errorResponse(
              "No Company Context knowledge pill found for '" + fqn + "'",
              Response.Status.NOT_FOUND);
    }
    return result;
  }

  /**
   * A {@link ContextMemory} FQN is a single name part, so a pill name with dots (e.g. one extracted
   * by 2.1 pre-releases, named after its file: {@code report.md-<uuid>}) is stored quoted. MCP
   * clients routinely hand the value back unquoted; {@link FullyQualifiedName#quoteName(String)}
   * restores the canonical quoting (and is a no-op when the value is already correctly quoted), so
   * the by-name lookup resolves whichever form the client supplies.
   */
  private static ContextMemory fetchPill(String fqn) {
    String normalizedFqn = FullyQualifiedName.quoteName(fqn);
    LOG.debug("Getting company context pill: {} (normalized fqn: {})", fqn, normalizedFqn);
    return Entity.getEntityByName(
        Entity.CONTEXT_MEMORY,
        normalizedFqn,
        ContextMemoryVisibility.guardFields(Entity.CONTEXT_MEMORY, PILL_FIELDS),
        null);
  }

  /** Keep the error for a hidden pill indistinguishable from an unavailable pill. */
  private static boolean isExposablePill(
      ContextMemory memory, CatalogSecurityContext securityContext) {
    return memory.getSourceType() == ContextMemorySourceType.FILE_EXTRACTION
        && memory.getEntityStatus() == ContextMemoryStatus.APPROVED
        && !ContextMemoryVisibility.filterByVisibility(List.of(memory), securityContext).isEmpty();
  }

  static Map<String, Object> projectPill(ContextMemory memory) {
    Map<String, Object> pill = new HashMap<>();
    pill.put("fullyQualifiedName", memory.getFullyQualifiedName());
    pill.put("name", memory.getName());
    putIfPresent(pill, "title", memory.getTitle());
    putIfPresent(pill, "question", memory.getQuestion());
    putIfPresent(pill, "answer", memory.getAnswer());
    putIfPresent(pill, "summary", memory.getSummary());
    putIfPresent(pill, "memoryType", memory.getMemoryType());
    if (memory.getSourceFile() != null) {
      pill.put("sourceFile", memory.getSourceFile().getFullyQualifiedName());
    }
    return pill;
  }

  private static Map<String, Object> projectVisiblePill(
      ContextMemory memory, CatalogSecurityContext securityContext) {
    ContextMemory copy = JsonUtils.deepCopy(memory, ContextMemory.class);
    ContextMemoryDocumentAccess.redactDocuments(List.of(copy), securityContext);
    return projectPill(copy);
  }

  private static void putIfPresent(Map<String, Object> pill, String key, Object value) {
    if (value != null) {
      pill.put(key, value);
    }
  }

  // --- by question ------------------------------------------------------------------------------

  private static Map<String, Object> runSearch(
      String query, Map<String, Object> params, Caller caller) {
    Map<String, Object> result;
    VectorIndexService vectorService = Entity.getSearchRepository().getVectorIndexService();
    if (!Entity.getSearchRepository().isVectorEmbeddingEnabled() || vectorService == null) {
      result =
          errorResponse(
              "Semantic search is not enabled. Configure vector embeddings in the OpenMetadata"
                  + " server settings. Reading a pill by 'fqn' does not need it.");
    } else {
      result = search(vectorService, query, params, caller);
    }
    return result;
  }

  private static Map<String, Object> search(
      VectorIndexService vectorService, String query, Map<String, Object> params, Caller caller) {
    int size = Math.min(Math.max(McpParams.getInt(params, "size", DEFAULT_SIZE), 1), MAX_SIZE);
    int from =
        VectorPagingContract.cursorOffsetOrDefault(
            params, Math.max(McpParams.getInt(params, "from", 0), 0));
    Map<String, Object> result;
    try {
      VectorSearchResponse response =
          vectorService.searchFileMemories(
              new VectorSearchParameters(
                  query,
                  searchFilters(),
                  size,
                  from,
                  DEFAULT_K,
                  DEFAULT_THRESHOLD,
                  null,
                  DefaultAuthorizer.getSubjectContext(caller.securityContext()),
                  null));
      result = buildResponse(query, response, size, from, caller);
    } catch (Exception e) {
      LOG.error("Company context search failed: {}", e.getMessage(), e);
      result = errorResponse("Company context search failed: " + McpResponseTrim.safeMessage(e));
    }
    return result;
  }

  private static Map<String, List<String>> searchFilters() {
    return Map.of(
        "entityType", List.of(Entity.CONTEXT_MEMORY),
        "sourceType", List.of(ContextMemorySourceType.FILE_EXTRACTION.value()),
        "visibility", List.of(MemoryVisibility.ENTITY.value(), MemoryVisibility.SHARED.value()),
        "entityStatus", List.of(ContextMemoryStatus.APPROVED.value()));
  }

  private static Map<String, Object> buildResponse(
      String query, VectorSearchResponse response, int requestedSize, int from, Caller caller) {
    List<Map<String, Object>> ranked = listOrEmpty(response.getHits());
    List<SemanticSearchTool.ViewableHit> readable = readableHits(ranked, caller);
    final UnaryOperator<EntityReference> redactFile =
        ContextMemoryDocumentAccess.referenceRedaction(caller.securityContext());
    List<Map<String, Object>> pills = new ArrayList<>();
    readable.forEach(hit -> pills.add(projectHit(hit.hit(), redactFile)));
    Map<String, Object> result = new HashMap<>();
    result.put(QUERY_PARAM, query);
    result.put(RESULTS_KEY, pills);
    result.put(RETURNED_COUNT_KEY, pills.size());
    fitResultsToBudget(result, pills);
    int kept = (Integer) result.get(RETURNED_COUNT_KEY);
    VectorPagingContract.attach(
        result,
        new VectorPagingContract.Window(
            from,
            ranked.size(),
            SemanticSearchTool.consumedThrough(ranked.size(), readable, kept),
            requestedSize),
        response,
        "Showing %d knowledge pills. Pass 'nextCursor' to fetch the next page.");
    return result;
  }

  /**
   * The hits whose pill the caller may read, each checked on its pill as reading it by name is,
   * when a rule could decide a pill differently from the type. A hit naming no pill is dropped.
   */
  private static List<SemanticSearchTool.ViewableHit> readableHits(
      List<Map<String, Object>> ranked, Caller caller) {
    Predicate<Map<String, Object>> isReadable =
        !ranked.isEmpty() && pillsMayDiffer(caller) ? readablePills(ranked, caller) : hit -> true;
    List<SemanticSearchTool.ViewableHit> readable = new ArrayList<>();
    for (int rank = 0; rank < ranked.size(); rank++) {
      if (isReadable.test(ranked.get(rank))) {
        readable.add(new SemanticSearchTool.ViewableHit(ranked.get(rank), rank));
      }
    }
    return readable;
  }

  private static boolean pillsMayDiffer(Caller caller) {
    return RowDecisionGate.mayDiffer(
        DefaultAuthorizer.getSubjectContext(caller.securityContext()),
        Entity.CONTEXT_MEMORY,
        List.of(VIEW_ALL));
  }

  private static Predicate<Map<String, Object>> readablePills(
      List<Map<String, Object>> ranked, Caller caller) {
    List<EntityReference> pills =
        ranked.stream()
            .map(CompanyContextTool::pillId)
            .filter(Objects::nonNull)
            .map(id -> new EntityReference().withId(id).withType(Entity.CONTEXT_MEMORY))
            .toList();
    Set<UUID> readable =
        new ViewPermissionFilter(caller.authorizer())
            .viewableIds(caller.securityContext(), VIEW_ALL, pills);
    return hit -> readable.contains(pillId(hit));
  }

  /** A hit is a chunk of its pill, which {@code parentId} names; a whole-pill hit carries {@code id}. */
  private static UUID pillId(Map<String, Object> hit) {
    Object id = hit.getOrDefault("parentId", hit.get("id"));
    UUID pill = null;
    if (id != null) {
      try {
        pill = UUID.fromString(id.toString());
      } catch (IllegalArgumentException e) {
        LOG.debug("Company context hit carries an id that is not a UUID: {}", id);
      }
    }
    return pill;
  }

  /**
   * Keeps the response under the dispatch-level size cap by returning fewer <em>pills</em> (never
   * mangling the content of the ones kept), so the tool never falls through to the empty-stub nuke.
   */
  private static void fitResultsToBudget(
      Map<String, Object> result, List<Map<String, Object>> pills) {
    long overhead = overheadWithoutResults(result);
    int fit = ResponseBudget.fitCount(pills, overhead);
    if (fit < pills.size()) {
      List<Map<String, Object>> trimmed = new ArrayList<>(pills.subList(0, fit));
      result.put(RESULTS_KEY, trimmed);
      result.put(RETURNED_COUNT_KEY, trimmed.size());
      result.put(McpResponseTrim.HAS_MORE_KEY, true);
      result.put(
          McpResponseTrim.MESSAGE_KEY,
          String.format(
              "Returning %d of %d knowledge pills to stay within the response size budget. "
                  + "Refine the query or lower 'size' for a smaller response.",
              trimmed.size(), pills.size()));
    }
  }

  private static long overheadWithoutResults(Map<String, Object> result) {
    Object savedResults = result.remove(RESULTS_KEY);
    long overhead = McpResponseTrim.serializedLength(result);
    result.put(RESULTS_KEY, savedResults);
    return overhead;
  }

  /** A search hit carries the same fields as a stored pill, plus how well it matched. */
  private static Map<String, Object> projectHit(
      Map<String, Object> hit, UnaryOperator<EntityReference> redactFile) {
    Map<String, Object> pill = new HashMap<>();
    copy(hit, pill, "fullyQualifiedName");
    copy(hit, pill, "name");
    copy(hit, pill, "title");
    copy(hit, pill, "question");
    copy(hit, pill, "answer");
    copy(hit, pill, "summary");
    putIfPresent(pill, "sourceFile", projectSourceFile(hit.get("sourceFile"), redactFile));
    if (hit.containsKey("_score")) {
      pill.put("similarityScore", hit.get("_score"));
    }
    return pill;
  }

  private static EntityReference projectSourceFile(
      Object value, UnaryOperator<EntityReference> redactFile) {
    EntityReference source = null;
    if (value instanceof Map<?, ?> fields) {
      try {
        final EntityReference file = JsonUtils.convertValueLenient(fields, EntityReference.class);
        if (file.getId() != null && Entity.CONTEXT_FILE.equals(file.getType())) {
          // The index has already redacted references that carry only id and type.
          source = fields.size() == 2 ? file : redactFile.apply(file);
        }
      } catch (IllegalArgumentException invalidReference) {
        LOG.debug("Ignoring an invalid Company Context source file reference");
      }
    }
    return source;
  }

  /** Same rule as the by-name projection: a field the pill does not have is left out, not nulled. */
  private static void copy(Map<String, Object> from, Map<String, Object> to, String key) {
    putIfPresent(to, key, from.get(key));
  }

  private static Map<String, Object> errorResponse(String message) {
    Map<String, Object> result = new HashMap<>();
    result.put(RESULTS_KEY, Collections.emptyList());
    result.put(RETURNED_COUNT_KEY, 0);
    result.put(McpResponseTrim.ERROR_KEY, message);
    return result;
  }

  /** A failure the caller caused, tagged so telemetry does not count it as a server fault. */
  private static Map<String, Object> errorResponse(String message, Response.Status status) {
    Map<String, Object> result = errorResponse(message);
    result.put(McpResponseTrim.STATUS_CODE_KEY, status.getStatusCode());
    return result;
  }

  @Override
  public Map<String, Object> execute(
      Authorizer authorizer,
      Limits limits,
      CatalogSecurityContext securityContext,
      Map<String, Object> params) {
    throw new UnsupportedOperationException(
        "CompanyContextTool does not support limits enforcement.");
  }
}
