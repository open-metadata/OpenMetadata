package org.openmetadata.mcp.tools;

import static org.openmetadata.mcp.McpUtils.getToolProperties;

import io.modelcontextprotocol.spec.McpSchema;
import jakarta.ws.rs.WebApplicationException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.mcp.util.HiddenCharacters;
import org.openmetadata.mcp.util.McpResponseTrim;
import org.openmetadata.schema.entity.app.mcp.McpToolCallUsage;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.sdk.exception.WebServiceException;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.rdf.storage.RdfPolicyFilterUnavailableException;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.auth.CatalogSecurityContext;

@Slf4j
public class DefaultToolContext {
  public static final String CREATE_TERM_RELATION = "create_term_relation";
  private static final int STATUS_BAD_REQUEST = 400;
  private static final int STATUS_FORBIDDEN = 403;
  private static final int STATUS_NOT_FOUND = 404;
  private static final int STATUS_TOO_MANY_REQUESTS = 429;
  private static final int STATUS_INTERNAL_ERROR = 500;
  private static final int STATUS_GATEWAY_TIMEOUT = 504;
  private static final String RDF_POLICY_FILTER_UNAVAILABLE =
      RdfPolicyFilterUnavailableException.class.getSimpleName();
  private static final String OVERSIZED_ADVICE =
      "Response exceeded the size limit and was withheld. Narrow your request — use a more specific "
          + "query, request fewer results, or fetch a single entity by its fullyQualifiedName.";

  public DefaultToolContext() {}

  /**
   * Loads tool definitions from a JSON file located at the specified path.
   * The JSON file should contain an array of tool definitions under the "tools" key.
   *
   * @return List of McpSchema.Tool objects loaded from the JSON file.
   */
  public List<McpSchema.Tool> loadToolsDefinitionsFromJson(String toolFilePath) {
    return getToolProperties(toolFilePath);
  }

  public McpSchema.CallToolResult callTool(
      Authorizer authorizer,
      Limits limits,
      String toolName,
      CatalogSecurityContext securityContext,
      McpSchema.CallToolRequest request) {
    return callToolWithMetadata(authorizer, limits, toolName, securityContext, request).result();
  }

  /**
   * Phase 3 entry point. Returns the tool result alongside the metadata the {@link
   * org.openmetadata.mcp.usage.McpUsageRecorder} needs (latency + error category). Kept as a
   * separate method so the legacy single-result signature stays available for external callers
   * that haven't migrated yet.
   */
  public CallToolOutcome callToolWithMetadata(
      Authorizer authorizer,
      Limits limits,
      String toolName,
      CatalogSecurityContext securityContext,
      McpSchema.CallToolRequest request) {
    long startNanos = System.nanoTime();
    LOG.info(
        "Catalog Principal: {} is trying to call the tool: {}",
        securityContext.getUserPrincipal().getName(),
        toolName);
    Map<String, Object> params = request.arguments();
    Object result;
    try {
      McpTool tool;
      switch (toolName) {
        case "search_metadata":
          tool = new SearchMetadataTool();
          result = tool.execute(authorizer, securityContext, params);
          break;
        case "semantic_search":
          result = new SemanticSearchTool().execute(authorizer, securityContext, params);
          break;
        case "get_entity_details":
          tool = new GetEntityTool();
          result = tool.execute(authorizer, securityContext, params);
          break;
        case "get_persona_context":
          result = new GetPersonaContextTool().execute(authorizer, securityContext, params);
          break;
        case "get_user_context":
          result = new GetUserContextTool().execute(authorizer, securityContext, params);
          break;
        case "find_context":
          result = new FindContextTool().execute(authorizer, securityContext, params);
          break;
        case "get_concept_context":
          result = new GetConceptContextTool().execute(authorizer, securityContext, params);
          break;
        case "company_context":
          result = new CompanyContextTool().execute(authorizer, securityContext, params);
          break;
        case "create_entity":
          result = new CreateEntityTool().execute(authorizer, limits, securityContext, params);
          break;
        case "describe_entity_type":
          result = new DescribeEntityTypeTool().execute(authorizer, securityContext, params);
          break;
        case CREATE_TERM_RELATION:
          result = new CreateTermRelationTool().execute(authorizer, securityContext, params);
          break;
        case "patch_entity":
          tool = new PatchEntityTool();
          result = tool.execute(authorizer, securityContext, params);
          break;
        case "get_entity_lineage":
          tool = new GetLineageTool();
          result = tool.execute(authorizer, securityContext, params);
          break;
        case "analyze_lineage_impact":
          result = new AnalyzeImpactTool().execute(authorizer, securityContext, params);
          break;
        case "create_lineage":
          result = new LineageTool().execute(authorizer, securityContext, params);
          break;
        case "get_test_definitions":
          result = new TestDefinitionsTool().execute(authorizer, securityContext, params);
          break;
        case "create_test_case":
          result = new CreateTestCaseTool().execute(authorizer, limits, securityContext, params);
          break;
        case "root_cause_analysis":
          result = new RootCauseAnalysisTool().execute(authorizer, securityContext, params);
          break;
        case "sparql_query":
          result = new SparqlQueryTool().execute(authorizer, securityContext, params);
          break;
        case "entity_neighborhood":
          result = new EntityNeighborhoodTool().execute(authorizer, securityContext, params);
          break;
        case "find_by_tag":
          result = new FindByTagTool().execute(authorizer, securityContext, params);
          break;
        case "shacl_validate":
          result = new ShaclValidateTool().execute(authorizer, securityContext, params);
          break;
        case "ontology_describe":
          result = new OntologyDescribeTool().execute(authorizer, securityContext, params);
          break;
        default:
          return new CallToolOutcome(
              errorResult(errorPayload("Unknown function: " + toolName, STATUS_BAD_REQUEST)),
              elapsedMs(startNanos),
              McpToolCallUsage.ErrorCategory.VALIDATION);
      }

      McpSchema.CallToolResult success = buildSuccessResult(result, toolName);
      return new CallToolOutcome(success, elapsedMs(startNanos), resultErrorCategory(result));
    } catch (AuthorizationException ex) {
      LOG.warn("Authorization error: {}", ex.getMessage());
      Map<String, Object> error =
          errorPayload(
              String.format("Authorization error: %s", McpResponseTrim.safeMessage(ex)),
              STATUS_FORBIDDEN);
      return new CallToolOutcome(
          errorResult(error), elapsedMs(startNanos), McpToolCallUsage.ErrorCategory.AUTH);
    } catch (Exception ex) {
      int statusCode = resolveStatusCode(ex);
      logToolFailure(toolName, ex, statusCode);
      Map<String, Object> error =
          errorPayload(
              String.format(
                  "Error executing tool: %s",
                  McpResponseTrim.summarizeFailure(ex, isServerFault(statusCode))),
              statusCode);
      return new CallToolOutcome(errorResult(error), elapsedMs(startNanos), classifyException(ex));
    }
  }

  /**
   * Logs a failed tool call at a level matching who has to act on it. A 4xx means the caller sent a
   * bad argument - an unknown field, a missing entity, a denied permission - which the model is
   * expected to correct on retry, so it must not reach ERROR and page an operator through the alert
   * pipeline. Only a genuine server fault (5xx) does.
   */
  private static void logToolFailure(String toolName, Exception ex, int statusCode) {
    if (isServerFault(statusCode)) {
      LOG.error("Error executing tool '{}': {}", toolName, ex.getMessage(), ex);
    } else {
      LOG.warn("Tool '{}' rejected the request ({}): {}", toolName, statusCode, ex.getMessage());
    }
  }

  static boolean isServerFault(int statusCode) {
    return statusCode >= STATUS_INTERNAL_ERROR;
  }

  /**
   * Builds the non-exception dispatch result. Attaches the tool's own payload as {@code
   * structuredContent} (MCP spec machine-readable output) next to the serialized {@code TextContent}
   * so structured-aware clients skip re-parsing the string. Sets the protocol {@code isError} flag
   * from {@link #logicalError} so a tool that returns a soft {@code error}-key map is reported as a
   * failure rather than a silent success. Truncation ({@code truncated:true}) and partial pages
   * ({@code hasMore:true}) are successful partial responses, so they stay unflagged.
   */
  static McpSchema.CallToolResult buildSuccessResult(Object result, String toolName) {
    boolean isError = logicalError(result);
    BudgetedResult budgeted = withoutHiddenCharacters(applyBudget(result, toolName));
    return McpSchema.CallToolResult.builder()
        .content(List.of(McpSchema.TextContent.builder(budgeted.json()).build()))
        .structuredContent(budgeted.payload())
        .isError(isError)
        .build();
  }

  /** A call refused before it reaches any tool, answered in the shape of a tool's own 403. */
  public static CallToolOutcome forbidden(String message) {
    return new CallToolOutcome(
        errorResult(errorPayload(message, STATUS_FORBIDDEN)),
        0L,
        McpToolCallUsage.ErrorCategory.AUTH);
  }

  /** A call over the caller's tool-call limit, answered as a tool error the model can act on. */
  public static CallToolOutcome rateLimited(String message) {
    return new CallToolOutcome(
        errorResult(errorPayload(message, STATUS_TOO_MANY_REQUESTS)),
        0L,
        McpToolCallUsage.ErrorCategory.RATE_LIMIT);
  }

  private static McpSchema.CallToolResult errorResult(Map<String, Object> error) {
    return McpSchema.CallToolResult.builder()
        .content(List.of(McpSchema.TextContent.builder(JsonUtils.pojoToJson(error)).build()))
        .structuredContent(error)
        .isError(true)
        .build();
  }

  private static Map<String, Object> errorPayload(String message, int statusCode) {
    return Map.of(McpResponseTrim.ERROR_KEY, message, McpResponseTrim.STATUS_CODE_KEY, statusCode);
  }

  /** A result is a logical failure when it is a map carrying a non-null {@link McpResponseTrim#ERROR_KEY}. */
  static boolean logicalError(Object result) {
    return result instanceof Map<?, ?> map && map.get(McpResponseTrim.ERROR_KEY) != null;
  }

  /**
   * Telemetry bucket for a non-exception result: {@code null} for a successful (or partial) response,
   * otherwise the category implied by the soft error's {@code statusCode}. Mirrors the exception-path
   * buckets so a soft {@code error} map and the equivalent thrown exception land in the same tile.
   */
  static McpToolCallUsage.ErrorCategory resultErrorCategory(Object payload) {
    McpToolCallUsage.ErrorCategory category = null;
    if (logicalError(payload)) {
      category = categoryForStatus(((Map<?, ?>) payload).get(McpResponseTrim.STATUS_CODE_KEY));
    }
    return category;
  }

  private static McpToolCallUsage.ErrorCategory categoryForStatus(Object statusCode) {
    if (!(statusCode instanceof Number number)) {
      return McpToolCallUsage.ErrorCategory.INTERNAL;
    }
    return switch (number.intValue()) {
      case STATUS_BAD_REQUEST, STATUS_NOT_FOUND -> McpToolCallUsage.ErrorCategory.VALIDATION;
      case STATUS_TOO_MANY_REQUESTS -> McpToolCallUsage.ErrorCategory.RATE_LIMIT;
      case STATUS_FORBIDDEN -> McpToolCallUsage.ErrorCategory.AUTH;
      case STATUS_GATEWAY_TIMEOUT -> McpToolCallUsage.ErrorCategory.TIMEOUT;
      default -> McpToolCallUsage.ErrorCategory.INTERNAL;
    };
  }

  /**
   * Maps an arbitrary exception type to one of the {@link McpToolCallUsage.ErrorCategory} values.
   * Walks the cause chain because the tool wrappers usually rethrow framework errors wrapped in
   * a {@link RuntimeException}. Defaults to {@link McpToolCallUsage.ErrorCategory#INTERNAL} when
   * no specific bucket matches.
   */
  protected static McpToolCallUsage.ErrorCategory classifyException(Throwable t) {
    CategoryMatcher matched = matchException(t);
    return matched != null ? matched.category() : McpToolCallUsage.ErrorCategory.INTERNAL;
  }

  /**
   * Resolves the HTTP-style status code returned to the client for a failed tool call. Kept
   * separate from {@link #classifyException} (which buckets for telemetry) because the wire status
   * is a distinct concern: a missing entity is a 404 and a bad argument is a 400, even though both
   * bucket as {@code VALIDATION}. Defaults to 500 when no specific matcher applies.
   */
  protected static int resolveStatusCode(Throwable t) {
    CategoryMatcher matched = matchException(t);
    return matched != null ? matched.statusCode() : STATUS_INTERNAL_ERROR;
  }

  private static CategoryMatcher matchException(Throwable t) {
    CategoryMatcher result = null;
    // Identity-based visited set bounds the walk: a malformed cause cycle (A.cause=B, B.cause=A)
    // would otherwise spin forever. seen.add returns false on a revisit, ending the loop.
    Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    Throwable cursor = t;
    while (cursor != null && result == null && seen.add(cursor)) {
      result = matchSingle(cursor);
      cursor = cursor.getCause();
    }
    return result;
  }

  /**
   * The status the backend already reported, when the exception carries one.
   *
   * <p>A search-client {@code ResponseException} embeds {@code status line [HTTP/1.1 400 Bad
   * Request]} in its message but matches none of the name or message rules below, so it fell through
   * to the default 500. {@link McpResponseTrim#summarizeFailure} turns a 5xx into "this is a backend
   * fault, retrying will not help" - so a caller with a malformed {@code queryFilter} was told its
   * arguments were fine. The reverse fired too: a real 5xx mentioning {@code
   * index_not_found_exception} matched the "not found" rule and became a 404.
   *
   * <p>Believing the reported status settles both. Only 4xx and 5xx are taken; anything else falls
   * through to the keyword table.
   */
  private static CategoryMatcher reportedStatus(String message) {
    CategoryMatcher matched = null;
    Matcher status = REPORTED_HTTP_STATUS.matcher(message);
    if (status.find()) {
      int code = Integer.parseInt(status.group(1));
      if (code >= STATUS_BAD_REQUEST) {
        matched = new CategoryMatcher(meta -> true, categoryForStatus(code), code);
      }
    }
    return matched;
  }

  /**
   * The status an exception already carries, when it blames the caller. A {@code SearchException}
   * reports the engine's 400 for a malformed {@code queryFilter} or a page past the result window,
   * but its message names no status and no keyword below, so it fell through to 500 and the caller
   * was told its arguments were fine. Only a 4xx is taken: a carried 500 is often a constructor
   * default, and the keyword table still tells a timeout from an outage.
   */
  private static CategoryMatcher carriedClientStatus(Throwable cursor) {
    int status =
        switch (cursor) {
          case WebServiceException e -> e.getResponse().getStatus();
          case WebApplicationException e -> e.getResponse().getStatus();
          default -> 0;
        };
    boolean isClientError = status >= STATUS_BAD_REQUEST && status < STATUS_INTERNAL_ERROR;
    return isClientError
        ? new CategoryMatcher(meta -> true, categoryForStatus(status), status)
        : null;
  }

  /** Matches the {@code status line [HTTP/1.1 400 Bad Request]} a search client embeds in its message. */
  private static final Pattern REPORTED_HTTP_STATUS =
      Pattern.compile("status line \\[http/\\d(?:\\.\\d)? (\\d{3})");

  /**
   * Pairing of an exception (name, message) predicate with the telemetry bucket and HTTP status it
   * should produce. Kept as a static table so adding a new category (or extending an existing one
   * with a new keyword) is a one-line change rather than another {@code else if} branch.
   */
  private record CategoryMatcher(
      Predicate<ExceptionMeta> matches, McpToolCallUsage.ErrorCategory category, int statusCode) {}

  /** Lower-cased name + message pair so each matcher inspects both without re-parsing. */
  private record ExceptionMeta(String name, String message) {}

  /**
   * Ordered category table. Check order matters: more specific patterns sit before broader ones so
   * a {@code RateLimitException} doesn't get caught by the generic message-substring rules below
   * it. {@code AUTH} sits above {@code VALIDATION} because some auth exceptions ({@code
   * AuthorizationException}) extend {@code IllegalArgumentException}-style hierarchies and would
   * otherwise be mis-bucketed.
   */
  private static final List<CategoryMatcher> CATEGORY_MATCHERS =
      List.of(
          new CategoryMatcher(
              meta ->
                  meta.name().contains("RateLimit")
                      // A refused or deferred graph read the caller may repeat shortly.
                      || meta.name().contains("RdfRetryLater")
                      || meta.name().contains("QueryCapacity")
                      || meta.message().contains("rate limit"),
              McpToolCallUsage.ErrorCategory.RATE_LIMIT,
              STATUS_TOO_MANY_REQUESTS),
          new CategoryMatcher(
              meta ->
                  meta.name().contains("Authorization")
                      || meta.name().contains("Forbidden")
                      || meta.name().contains("Unauthorized")
                      || meta.name().contains("FederationDisallowed")
                      || meta.message().contains("forbidden")
                      || meta.message().contains("unauthorized")
                      || meta.message().contains("access denied")
                      || meta.message().contains("permission denied"),
              McpToolCallUsage.ErrorCategory.AUTH,
              STATUS_FORBIDDEN),
          // A disabled RDF triplestore, or a degraded projection that only a full rebuild clears,
          // is a deployment state, not an outage. Left unmatched it fell through to 500, and
          // summarizeFailure then told the caller the backend was broken and that a narrower
          // request might help - both wrong. Matched by name so the message text stays free to
          // change.
          new CategoryMatcher(
              meta ->
                  meta.name().contains("RdfNotEnabled")
                      || meta.name().contains("RdfProjectionDegraded")
                      || meta.name().contains(RDF_POLICY_FILTER_UNAVAILABLE),
              McpToolCallUsage.ErrorCategory.VALIDATION,
              STATUS_BAD_REQUEST),
          // Validation by class name runs before the NotFound message heuristic below, so a
          // bad-argument exception whose message merely contains "not found" (e.g.
          // IllegalArgumentException("parameter not found")) stays a 400 rather than a 404.
          new CategoryMatcher(
              meta ->
                  meta.name().contains("Validation")
                      || meta.name().contains("IllegalArgument")
                      || meta.name().contains("BadRequest")
                      || meta.message().contains("invalid argument")
                      // A caller's queryFilter is parsed before the request is sent, so this
                      // failure carries no reported status and used to default to 500 - reporting
                      // the caller's own malformed DSL as a backend outage.
                      || meta.message().contains("json parsing failed")
                      || meta.message().contains("failed to parse"),
              McpToolCallUsage.ErrorCategory.VALIDATION,
              STATUS_BAD_REQUEST),
          new CategoryMatcher(
              meta -> meta.name().contains("NotFound") || meta.message().contains("not found"),
              McpToolCallUsage.ErrorCategory.VALIDATION,
              STATUS_NOT_FOUND),
          new CategoryMatcher(
              meta ->
                  meta.name().contains("Timeout")
                      || meta.message().contains("timeout")
                      || meta.message().contains("timed out"),
              McpToolCallUsage.ErrorCategory.TIMEOUT,
              STATUS_GATEWAY_TIMEOUT));

  /**
   * Returns the matcher (category + status) for the supplied throwable's name or message, or
   * {@code null} when no specific bucket applies. Kept separate from {@link #matchException} so the
   * cause-chain walk reads as a single linear loop.
   */
  private static CategoryMatcher matchSingle(Throwable cursor) {
    ExceptionMeta meta =
        new ExceptionMeta(
            cursor.getClass().getSimpleName(),
            cursor.getMessage() == null ? "" : cursor.getMessage().toLowerCase(Locale.ROOT));
    CategoryMatcher carried = carriedClientStatus(cursor);
    CategoryMatcher reported = carried != null ? carried : reportedStatus(meta.message());
    return reported != null
        ? reported
        : CATEGORY_MATCHERS.stream()
            .filter(matcher -> matcher.matches().test(meta))
            .findFirst()
            .orElse(null);
  }

  private static long elapsedMs(long startNanos) {
    return (System.nanoTime() - startNanos) / 1_000_000L;
  }

  /**
   * Serializes a tool result once and, only when it exceeds {@link
   * McpResponseTrim#MAX_RESPONSE_CHARS}, replaces it with a generic {@code truncated:true} envelope.
   * This is the dispatch-level floor that bounds tools without their own per-tool trim ({@code
   * get_entity_details}, {@code get_test_definitions}) and backstops the rest. The happy path
   * serializes exactly once; the re-serialization runs only on the rare oversized path.
   *
   * <p>Public so the Collate dispatcher ({@code CollateToolContext}), which builds its own success
   * result for Collate-only tools, applies the same floor instead of re-implementing it.
   */
  public static String serializeWithinBudget(Object result, String toolName) {
    return withoutHiddenCharacters(applyBudget(result, toolName)).json();
  }

  /**
   * Tool results carry text people wrote, so characters a reader cannot see are removed before a
   * model reads them. Our JSON writer leaves non-ASCII unescaped, so stripping the serialized text
   * strips every string in it; the payload is re-read only when something was removed, so the text
   * and {@code structuredContent} stay the same. ADR:2026-12-15-mcp-tool-results-drop-hidden-characters
   */
  static BudgetedResult withoutHiddenCharacters(BudgetedResult budgeted) {
    String visible = HiddenCharacters.strip(budgeted.json());
    return visible.equals(budgeted.json())
        ? budgeted
        : new BudgetedResult(JsonUtils.readValue(visible, Object.class), visible);
  }

  /**
   * Serializes a tool result once and, when it exceeds {@link McpResponseTrim#MAX_RESPONSE_CHARS},
   * swaps in the generic {@code truncated:true} envelope. Returns both the effective payload and its
   * JSON so the dispatch layer can attach the same object as {@code structuredContent} that it writes
   * as {@code TextContent} — the two must never diverge. The happy path serializes exactly once; the
   * re-serialization runs only on the rare oversized path.
   */
  static BudgetedResult applyBudget(Object result, String toolName) {
    String serialized = JsonUtils.pojoToJson(result);
    Object payload = result;
    if (serialized.length() > McpResponseTrim.maxResponseChars()) {
      LOG.warn(
          "[MCP] tool '{}' response {} chars exceeds {} budget; returning truncation envelope",
          toolName,
          serialized.length(),
          McpResponseTrim.maxResponseChars());
      payload =
          McpResponseTrim.oversizedEnvelope(
              serialized.length(), Map.of("tool", toolName), OVERSIZED_ADVICE);
      serialized = JsonUtils.pojoToJson(payload);
    }
    return new BudgetedResult(payload, serialized);
  }

  /** Effective wire payload plus its serialization, kept together so both content forms agree. */
  record BudgetedResult(Object payload, String json) {}

  /**
   * Phase 3 — tuple returned by {@link #callToolWithMetadata} so the MCP server can record the
   * call with full diagnostic detail without re-classifying the exception or re-measuring the
   * latency at its level.
   */
  public record CallToolOutcome(
      McpSchema.CallToolResult result,
      long latencyMs,
      McpToolCallUsage.ErrorCategory errorCategory) {}
}
