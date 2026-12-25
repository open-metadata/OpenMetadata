package org.openmetadata.mcp.tools;

import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;
import static org.openmetadata.schema.type.MetadataOperation.VIEW_ALL;
import static org.openmetadata.schema.type.MetadataOperation.VIEW_BASIC;
import static org.openmetadata.service.security.DefaultAuthorizer.getSubjectContext;

import com.fasterxml.jackson.core.io.CharTypes;
import com.google.common.annotations.VisibleForTesting;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.openmetadata.mcp.AiSkillResource;
import org.openmetadata.mcp.util.McpParams;
import org.openmetadata.mcp.util.McpResponseTrim;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.entity.ai.AISkill;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.entity.data.Page;
import org.openmetadata.schema.entity.data.PageType;
import org.openmetadata.schema.entity.teams.User;
import org.openmetadata.schema.tests.TestCase;
import org.openmetadata.schema.type.AIContext;
import org.openmetadata.schema.type.Edge;
import org.openmetadata.schema.type.EntityLineage;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.aicontext.AIContextBuilder;
import org.openmetadata.service.aicontext.AIContextMarkdown;
import org.openmetadata.service.aicontext.PromptText;
import org.openmetadata.service.authoring.ArticleMarkdownService;
import org.openmetadata.service.exception.EntityNotFoundException;
import org.openmetadata.service.jdbi3.AISkillRepository;
import org.openmetadata.service.jdbi3.LineageRepository;
import org.openmetadata.service.limits.Limits;
import org.openmetadata.service.lineage.LineagePermissionFilter;
import org.openmetadata.service.ontology.OntologyChangeSetReadAccess;
import org.openmetadata.service.search.vector.PageBodyTextContributor;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.auth.CatalogSecurityContext;
import org.openmetadata.service.security.mask.PIIMasker;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

@Slf4j
public class GetEntityTool implements McpTool {

  // Fields to exclude from response to optimize LLM context usage
  // These fields are typically verbose and not useful for LLM understanding
  private static final List<String> EXCLUDE_FIELDS =
      List.of(
          "version",
          "updatedAt",
          "updatedBy",
          "changeDescription",
          "incrementalChangeDescription",
          "followers",
          "votes",
          "totalVotes",
          "usageSummary",
          "sourceHash",
          "fqnParts",
          "fqnHash",
          "entityRelationship",
          "processedLineage",
          "upstreamLineage",
          "changeSummary",
          "tierSources",
          "tagSources",
          "descriptionSources",
          "columnDescriptionStatus",
          "descriptionStatus");

  private static final String COLUMNS_KEY = "columns";
  private static final String ENTITIES_PARAM = "entities";
  private static final char REFERENCE_SEPARATOR = ':';
  private static final int MAX_BATCH = 10;
  private static final int MAX_BATCH_REFERENCE_LENGTH = 200;
  private static final String BAD_REFERENCE_MESSAGE =
      "Expected 'entityType:fqn', e.g. 'table:svc.db.schema.orders'";

  private static final String INCLUDE_PARAM = "include";
  private static final String INCLUDE_LINEAGE = "lineage";
  private static final String INCLUDE_QUALITY = "quality";
  private static final String INCLUDE_CONTEXT = "context";
  private static final String INCLUDE_CONTENT = "content";
  private static final String FORMAT_PARAM = "format";
  private static final String QUERY_PARAM = "query";
  private static final String PASSAGES_PARAM = "passages";
  private static final String CONTENT_KEY = "content";
  private static final String FORMAT_JSON = "json";
  private static final String FORMAT_MARKDOWN = "markdown";
  private static final int DEFAULT_PASSAGES = 3;
  private static final int MAX_PASSAGES = 10;
  private static final String TEST_SUITE_KEY = "testSuite";
  private static final String CERTIFICATION_KEY = "certification";
  private static final String LIFE_CYCLE_KEY = "lifeCycle";

  /** Two hops. The second one is what tells a caller whether a lone neighbour starts a chain. */
  private static final int REACH_DEPTH = 2;

  private static final String COLUMN_OFFSET_PARAM = "columnOffset";
  private static final String COLUMN_LIMIT_PARAM = "columnLimit";
  private static final String TOTAL_COLUMNS_KEY = "totalColumns";
  private static final String RETURNED_COLUMNS_KEY = "returnedColumns";
  private static final String COLUMN_OFFSET_KEY = "columnOffset";
  private static final String COLUMNS_TRUNCATED_KEY = "columnsTruncated";
  private static final String HAS_MORE_COLUMNS_KEY = "hasMoreColumns";
  private static final String COLUMNS_MESSAGE_KEY = "columnsMessage";
  private static final String OVERSIZED_COLUMN_OFFSET_KEY = "oversizedColumnOffset";

  private static final int DEFAULT_COLUMN_OFFSET = 0;
  private static final int NO_COLUMN_LIMIT = -1;

  private record TextField(List<String> path, String flag) {}

  private static final Map<String, List<TextField>> CAPPED_TEXT_FIELDS =
      Map.of(
          Entity.TABLE,
          List.of(
              new TextField(List.of("schemaDefinition"), "schemaDefinitionTruncated"),
              new TextField(List.of("dataModel", "sql"), "sqlTruncated"),
              new TextField(List.of("dataModel", "rawSql"), "sqlTruncated")),
          Entity.DASHBOARD_DATA_MODEL,
          List.of(new TextField(List.of("sql"), "sqlTruncated")),
          Entity.STORED_PROCEDURE,
          List.of(
              new TextField(List.of("storedProcedureCode", "code"), "codeTruncated"),
              new TextField(List.of("code"), "codeTruncated")),
          Entity.QUERY,
          List.of(new TextField(List.of("query"), "queryTruncated")),
          Entity.PIPELINE,
          List.of(new TextField(List.of("tasks", "taskSQL"), "taskSQLTruncated")));

  /**
   * SQL and DDL cannot be paginated. Leave realistic statements intact while preventing a runaway
   * generated field from pushing the response past the dispatch cap and discarding the payload.
   * See ADR:2026-12-04-get-entity-details-batches-fit-the-response-limit.
   */
  private static final int MAX_TEXT_FIELD_CHARS = 30_000;

  /**
   * Several unpageable fields can together exhaust the response budget even with individual caps.
   * See ADR:2026-12-04-get-entity-details-batches-fit-the-response-limit.
   */
  private static final int MAX_ENTITY_TEXT_CHARS = 60_000;

  // Keep the 30k/60k allowances at the default cap and preserve headroom at lower configured caps.
  private static final double TEXT_FIELD_BUDGET_FACTOR = 0.3;
  private static final double ENTITY_TEXT_BUDGET_FACTOR = 0.6;
  private static final int[] JSON_ASCII_ESCAPES = CharTypes.get7BitOutputEscapes();

  /**
   * Fraction of {@link McpResponseTrim#MAX_RESPONSE_CHARS} the windowed columns may occupy. Leaves
   * headroom for the entity-level fields and the window markers so the assembled response lands
   * comfortably below the dispatch-level cap rather than right at it.
   */
  private static final double COLUMN_BUDGET_FACTOR = 0.8;

  @Override
  public Map<String, Object> execute(
      Authorizer authorizer, CatalogSecurityContext securityContext, Map<String, Object> params)
      throws IOException {
    List<String> batch = McpParams.getStringList(params, ENTITIES_PARAM);
    Map<String, Object> result;
    if (batch.isEmpty()) {
      result =
          readOne(
              authorizer,
              securityContext,
              params,
              CommonUtils.requireNonBlank(params.get("entityType"), "entityType"),
              CommonUtils.requireNonBlank(params.get("fqn"), "fqn"));
    } else {
      result = readMany(authorizer, securityContext, params, batch);
    }
    return result;
  }

  /**
   * Reads up to {@link #MAX_BATCH} entities in one call instead of one call each.
   *
   * <p>Each entity resolves on its own, so an unknown type, a missing asset or a denied permission
   * returns an {@code error} entry for that entity rather than failing the whole call.
   */
  private Map<String, Object> readMany(
      Authorizer authorizer,
      CatalogSecurityContext securityContext,
      Map<String, Object> params,
      List<String> batch) {
    List<Map<String, Object>> entities = new ArrayList<>();
    for (String reference : batch.subList(0, Math.min(batch.size(), MAX_BATCH))) {
      entities.add(readBatchEntry(authorizer, securityContext, params, reference));
    }
    Map<String, Object> result = new LinkedHashMap<>();
    result.put("entities", entities);
    result.put("requested", batch.size());
    result.put("returned", entities.size());
    if (batch.size() > MAX_BATCH) {
      result.put(
          McpResponseTrim.MESSAGE_KEY,
          String.format(
              "%d entities requested, %d returned. Ask for at most %d per call.",
              batch.size(), entities.size(), MAX_BATCH));
    }
    int cap = McpResponseTrim.maxResponseChars();
    if (McpResponseTrim.serializedLength(result) > cap) {
      fitBatch(result, entities, batch, cap);
    }
    return result;
  }

  /**
   * Dispatch accepts responses up to the hard cap, so use that room to retain useful entries.
   * A large early entry should not prevent smaller later entries from being returned.
   * See ADR:2026-12-04-get-entity-details-batches-fit-the-response-limit.
   */
  private static void fitBatch(
      Map<String, Object> result,
      List<Map<String, Object>> entities,
      List<String> references,
      int cap) {
    List<Map<String, Object>> fallbacks = new ArrayList<>();
    List<Map<String, Object>> candidates = new ArrayList<>();
    List<Integer> omitted = new ArrayList<>();
    List<Integer> kept = new ArrayList<>();
    int[] sizes = new int[entities.size()];
    for (int i = 0; i < entities.size(); i++) {
      String reference = references.get(i);
      int end = Math.min(reference.length(), MAX_BATCH_REFERENCE_LENGTH);
      if (end < reference.length()
          && Character.isSurrogatePair(reference.charAt(end - 1), reference.charAt(end))) {
        end--;
      }
      String echo = reference.substring(0, end);
      Map<String, Object> fallback = Map.of("index", i, "requested", echo, "omitted", true);
      Map<String, Object> entry = entities.get(i);
      if (entry.get(McpResponseTrim.ERROR_KEY) instanceof String error) {
        entry = batchError(echo, error);
      }
      fallbacks.add(fallback);
      candidates.add(entry);
      sizes[i] = McpResponseTrim.serializedLength(entry);
      omitted.add(i);
    }

    String countMessage = (String) result.getOrDefault(McpResponseTrim.MESSAGE_KEY, "");
    List<Map<String, Object>> fitted = new ArrayList<>(fallbacks);
    result.put("entities", fitted);
    result.put(McpResponseTrim.TRUNCATED_KEY, true);
    describeBatchOmissions(result, countMessage, omitted, sizes, cap);
    long remaining = cap - McpResponseTrim.serializedLength(result);
    for (int i = 0; i < candidates.size(); i++) {
      int extra = sizes[i] - McpResponseTrim.serializedLength(fallbacks.get(i));
      if (extra <= remaining) {
        fitted.set(i, candidates.get(i));
        omitted.remove(Integer.valueOf(i));
        kept.add(i);
        remaining -= extra;
      }
    }

    describeBatchOmissions(result, countMessage, omitted, sizes, cap);
    while (McpResponseTrim.serializedLength(result) > cap && !kept.isEmpty()) {
      int index = kept.removeLast();
      fitted.set(index, fallbacks.get(index));
      omitted.add(index);
      omitted.sort(Integer::compareTo);
      describeBatchOmissions(result, countMessage, omitted, sizes, cap);
    }
  }

  private static void describeBatchOmissions(
      Map<String, Object> result,
      String countMessage,
      List<Integer> omitted,
      int[] sizes,
      int cap) {
    String message =
        omitted.isEmpty()
            ? "Long error references were shortened to fit the response size limit."
            : "Response size limit omitted zero-based indexes "
                + omitted
                + ". Request them in a separate call.";
    if (omitted.stream().anyMatch(index -> sizes[index] > cap)) {
      message +=
          " For an entity that exceeds the limit on its own, try columnLimit or fewer include sections.";
    }
    result.put("omitted", omitted.size());
    result.put(
        McpResponseTrim.MESSAGE_KEY,
        countMessage.isEmpty() ? message : countMessage + " " + message);
  }

  /** One batch entry, with its own failure contained to itself. */
  private Map<String, Object> readBatchEntry(
      Authorizer authorizer,
      CatalogSecurityContext securityContext,
      Map<String, Object> params,
      String reference) {
    Map<String, Object> entry;
    EntityRef parsed = parseReference(reference);
    if (parsed == null) {
      entry = batchError(reference, BAD_REFERENCE_MESSAGE);
    } else {
      try {
        entry = readOne(authorizer, securityContext, params, parsed.entityType(), parsed.fqn());
      } catch (Exception e) {
        LOG.warn("Batch read failed for {}: {}", reference, e.getMessage());
        entry = batchError(reference, McpResponseTrim.safeMessage(e));
      }
    }
    return entry;
  }

  record EntityRef(String entityType, String fqn) {}

  /**
   * Splits {@code entityType:fqn} on the first colon only, because an FQN can contain colons.
   * Returns null when unparseable, so the caller can report it per entity.
   */
  @VisibleForTesting
  static EntityRef parseReference(String reference) {
    EntityRef parsed = null;
    if (reference != null) {
      int separator = reference.indexOf(REFERENCE_SEPARATOR);
      boolean parseable = separator > 0 && separator < reference.length() - 1;
      if (parseable) {
        String type = reference.substring(0, separator).trim();
        String fqn = reference.substring(separator + 1).trim();
        if (!type.isEmpty() && !fqn.isEmpty()) {
          parsed = new EntityRef(type, fqn);
        }
      }
    }
    return parsed;
  }

  private static Map<String, Object> batchError(String reference, String message) {
    Map<String, Object> entry = new LinkedHashMap<>();
    entry.put("requested", reference);
    entry.put(McpResponseTrim.ERROR_KEY, message);
    return entry;
  }

  private Map<String, Object> readOne(
      Authorizer authorizer,
      CatalogSecurityContext securityContext,
      Map<String, Object> params,
      String entityType,
      String fqn) {
    List<String> includes =
        McpParams.getStringList(params, INCLUDE_PARAM).stream().distinct().toList();
    requireDraftRead(authorizer, securityContext, entityType, fqn);
    boolean skillPackage = includes.contains(AiSkillResource.PACKAGE_INCLUDE);
    if (params.containsKey(AiSkillResource.REVISION) && !skillPackage) {
      throw new IllegalArgumentException("skillRevision requires include=['skillPackage']");
    }
    if (skillPackage && (includes.size() != 1 || !Entity.AI_SKILL.equals(entityType))) {
      throw new IllegalArgumentException("skillPackage must be the sole include for an aiSkill");
    }
    Map<String, Object> result;
    if (skillPackage || includes.equals(List.of(INCLUDE_CONTENT))) {
      var ctx =
          readKnowledgeForCaller(
              new IncludeContext(
                  authorizer, securityContext, entityType, fqn, null, options(params)));
      result =
          skillPackage
              ? new AiSkillPackage(ctx.fqn(), (AISkill) ctx.entity()).project(params)
              : contentOnly(ctx);
    } else {
      result =
          readFullDetails(
              authorizer, securityContext, params, new EntityRef(entityType, fqn), includes);
    }
    return result;
  }

  private Map<String, Object> readFullDetails(
      Authorizer authorizer,
      CatalogSecurityContext securityContext,
      Map<String, Object> params,
      EntityRef reference,
      List<String> includes) {
    String entityType = reference.entityType();
    String fqn = reference.fqn();
    // Authorize by FQN so entity-scoped tag/owner/domain policies are evaluated, not just the
    // resource-type permission.
    final ResourceContext<?> resourceContext = new ResourceContext<>(entityType, null, fqn);
    authorizer.authorize(
        securityContext, new OperationContext(entityType, VIEW_ALL), resourceContext);
    LOG.info("Getting details for entity type: {}, FQN: {}", entityType, fqn);
    int columnOffset =
        Math.max(0, McpParams.getInt(params, COLUMN_OFFSET_PARAM, DEFAULT_COLUMN_OFFSET));
    int columnLimit = McpParams.getInt(params, COLUMN_LIMIT_PARAM, NO_COLUMN_LIMIT);
    // Kept as the entity, not just its map: the content section needs the object, and reading it
    // a second time for that would be the same fetch twice in one request.
    EntityInterface<?> entity =
        CommonUtils.withVisibleEvidence(
            CommonUtils.readEntityDetailsForCaller(
                entityType, fqn, authorizer, securityContext, resourceContext),
            authorizer,
            securityContext);
    if (entity instanceof User user) {
      // The email is hidden from callers without PII access, as UserResource does. The user is
      // the copy maskSecrets made, so this does not touch the repository's entity.
      PIIMasker.maskUser(authorizer, securityContext, user);
    } else if (entity instanceof TestCase testCase) {
      PIIMasker.getTestCase(testCase, authorizer, securityContext);
    }
    Map<String, Object> entityData = JsonUtils.getMap(entity);

    // Clean response to optimize LLM context usage, then bound the columns array so a wide entity
    // stays under the dispatch-level size cap instead of being replaced by an empty stub.
    Map<String, Object> cleaned = cleanEntityResponse(entityType, entityData);
    resolveCertification(cleaned);
    Map<String, Object> windowed = applyColumnWindow(cleaned, columnOffset, columnLimit);
    if (entity instanceof Metric metric) {
      MetricVariants.addExpressions(
          windowed, metric, MetricVariants.viewableBy(authorizer, securityContext));
    }
    addIncludes(
        windowed,
        new IncludeContext(authorizer, securityContext, entityType, fqn, entity, options(params)),
        includes);
    return windowed;
  }

  /**
   * A change set holds operations no release has published, so it is read with the right that
   * edits its scope, as the REST resource does, whatever sections the call asks for.
   */
  private static void requireDraftRead(
      Authorizer authorizer,
      CatalogSecurityContext securityContext,
      String entityType,
      String fqn) {
    if (Entity.ONTOLOGY_CHANGE_SET.equals(entityType)) {
      OntologyChangeSetReadAccess.requireRead(
          authorizer,
          securityContext,
          Entity.getEntityByName(
              entityType, fqn, OntologyChangeSetReadAccess.SCOPE_FIELDS, Include.ALL));
    }
  }

  private static IncludeContext readKnowledgeForCaller(IncludeContext ctx) {
    boolean skill = Entity.AI_SKILL.equals(ctx.entityType());
    var resource =
        new ResourceContext<>(
            ctx.entityType(), null, ctx.fqn(), skill ? Include.NON_DELETED : null);
    ctx.authorizer()
        .authorize(
            ctx.securityContext(),
            new OperationContext(ctx.entityType(), skill ? VIEW_ALL : VIEW_BASIC),
            resource);
    EntityInterface<?> entity = ctx.entity();
    if (skill) {
      var live = resource.getEntity();
      if (live == null) {
        throw EntityNotFoundException.byName(ctx.fqn());
      }
      var repository = (AISkillRepository) Entity.getEntityRepository(Entity.AI_SKILL);
      entity = repository.getPublishedSkill(live.getId());
    } else if (entity == null) {
      entity =
          CommonUtils.readEntityForCaller(
              ctx.entityType(), ctx.fqn(), "", Include.NON_DELETED, ctx.securityContext());
    }
    return new IncludeContext(
        ctx.authorizer(),
        ctx.securityContext(),
        ctx.entityType(),
        ctx.fqn(),
        entity,
        ctx.options());
  }

  private static Map<String, Object> contentOnly(IncludeContext ctx) {
    Map<String, Object> result = new LinkedHashMap<>();
    result.put("entityType", ctx.entityType());
    result.put("fullyQualifiedName", ctx.fqn());
    result.put(INCLUDE_CONTENT, knowledgeContent(ctx));
    if (ctx.entity() instanceof AISkill skill
        && McpResponseTrim.serializedLength(result) > McpResponseTrim.maxResponseChars()) {
      result.put(INCLUDE_CONTENT, new AiSkillPackage(ctx.fqn(), skill).instructionsLocator());
    }
    return result;
  }

  /**
   * Folds lineage and test health into this response, so the caller does not spend a call on each.
   * Both are cheap in-process reads.
   *
   * <p>Each section degrades on its own: if one fails, its slot carries a note and the entity read
   * still succeeds.
   */
  /**
   * What an include section needs to fetch and authorize its own data. Each section reaches a
   * different entity than {@link #readOne} authorized - lineage the neighbours, quality the test
   * suite - so each carries the caller's identity.
   */
  private record IncludeContext(
      Authorizer authorizer,
      CatalogSecurityContext securityContext,
      String entityType,
      String fqn,
      EntityInterface<?> entity,
      ContentOptions options) {}

  /** How the knowledge sections render, shared by {@code context} and {@code content}. */
  private record ContentOptions(String query, String format, int passages) {
    boolean asJson() {
      return FORMAT_JSON.equalsIgnoreCase(format);
    }
  }

  private static ContentOptions options(Map<String, Object> params) {
    int requested = McpParams.getInt(params, PASSAGES_PARAM, DEFAULT_PASSAGES);
    return new ContentOptions(
        CommonUtils.optString(params, QUERY_PARAM),
        McpParams.getString(params, FORMAT_PARAM, FORMAT_MARKDOWN),
        Math.min(Math.max(requested, 1), MAX_PASSAGES));
  }

  private static void addIncludes(
      Map<String, Object> result, IncludeContext ctx, List<String> include) {
    if (nullOrEmpty(include)) {
      return;
    }
    if (include.contains(INCLUDE_LINEAGE)) {
      result.put(INCLUDE_LINEAGE, section(() -> neighbours(ctx), INCLUDE_LINEAGE, ctx.fqn()));
    }
    if (include.contains(INCLUDE_QUALITY)) {
      result.put(INCLUDE_QUALITY, section(() -> quality(result, ctx), INCLUDE_QUALITY, ctx.fqn()));
    }
    if (include.contains(INCLUDE_CONTEXT)) {
      result.put(INCLUDE_CONTEXT, section(() -> assetContext(ctx), INCLUDE_CONTEXT, ctx.fqn()));
    }
    if (include.contains(INCLUDE_CONTENT)) {
      result.put(INCLUDE_CONTENT, section(() -> knowledge(ctx), INCLUDE_CONTENT, ctx.fqn()));
    }
  }

  /**
   * The asset's Context Profile - attached business knowledge plus the type-specific structural
   * context (for a table: keys, frequent joins, partitions). Was {@code get_asset_context}, which
   * took the same {@code entityType} and {@code fqn} this tool already has and read them again.
   *
   * <p>Authorized against this specific asset rather than its type, so per-entity policies apply -
   * the same check the standalone tool made.
   */
  private static Object assetContext(IncludeContext ctx) {
    ctx.authorizer()
        .authorize(
            ctx.securityContext(),
            new OperationContext(ctx.entityType(), VIEW_ALL),
            new ResourceContext<>(ctx.entityType(), null, ctx.fqn()));
    if (masksTestCaseContent(ctx)) {
      return renderText(ctx, "");
    }
    AIContext context =
        new AIContextBuilder(ctx.entityType(), ctx.fqn())
            .withMetricSemantics(ctx.options().asJson())
            .withQuery(ctx.options().query())
            .withSecurity(ctx.authorizer(), ctx.securityContext())
            .build();
    return ctx.options().asJson()
        ? JsonUtils.getMap(context)
        : Map.of(FORMAT_PARAM, FORMAT_MARKDOWN, CONTENT_KEY, AIContextMarkdown.render(context));
  }

  /**
   * The body of a knowledge item - a whole article, or with a {@code query} only the passages that
   * answer it, using the per-chunk embeddings. Was {@code get_knowledge_content}.
   *
   * <p>Articles keep the standalone tool's VIEW_BASIC check. Skill instructions need the same
   * VIEW_ALL check for a resource read as for a full entity read.
   */
  private static Object knowledge(IncludeContext ctx) {
    return knowledgeContent(readKnowledgeForCaller(ctx));
  }

  private static Object knowledgeContent(IncludeContext ctx) {
    Object rendered;
    if (ctx.entity() instanceof AISkill skill) {
      rendered = renderText(ctx, skill.getInstructions());
    } else if (masksTestCaseContent(ctx)) {
      rendered = renderText(ctx, "");
    } else {
      String query = ctx.options().query();
      List<String> found =
          query != null && !query.isBlank() && vectorSearchEnabled()
              ? passages(ctx, query)
              : List.of();
      if (found.isEmpty()) {
        rendered = renderText(ctx, fullKnowledgeText(ctx));
      } else {
        rendered =
            ctx.options().asJson()
                ? Map.of("passages", found)
                : renderText(ctx, String.join("\n\n---\n\n", found));
      }
    }
    return rendered;
  }

  private static String fullKnowledgeText(IncludeContext ctx) {
    String body =
        ctx.entity() instanceof Page page && isArticle(page)
            ? PromptText.forArticleRead(
                new ArticleMarkdownService(new ViewPermissionFilter(ctx.authorizer()))
                    .forAgents(ctx.securityContext(), page.getDescription()))
            : AIContextBuilder.fullContentOf(ctx.entity());
    return body == null ? "" : body;
  }

  private static boolean masksTestCaseContent(IncludeContext ctx) {
    return ctx.entity() instanceof TestCase testCase
        && PIIMasker.shouldMaskTestCase(testCase, ctx.authorizer(), ctx.securityContext());
  }

  /**
   * The entity read is already authorized, so its chunks are searched as the caller. Search can
   * still withhold every chunk (an anchored or retired memory, or a body not chunked yet); the
   * caller then gets the full body rather than nothing.
   */
  private static List<String> passages(IncludeContext ctx, String query) {
    List<String> found =
        Entity.getSearchRepository()
            .getVectorIndexService()
            .searchChunksByParent(
                ctx.entity().getId().toString(),
                query,
                ctx.options().passages(),
                getSubjectContext(ctx.securityContext()));
    return ctx.entity() instanceof Page page ? readablePassages(page, found) : found;
  }

  private static List<String> readablePassages(Page page, List<String> passages) {
    return isArticle(page)
        ? PageBodyTextContributor.readableArticlePassages(page, passages)
        : passages.stream()
            .map(PromptText::forContentRead)
            .filter(passage -> !nullOrEmpty(passage) && !passage.isBlank())
            .toList();
  }

  private static boolean isArticle(Page page) {
    return page.getPageType() != PageType.QUICK_LINK;
  }

  private static Object renderText(IncludeContext ctx, String text) {
    return ctx.options().asJson()
        ? Map.of(CONTENT_KEY, text)
        : Map.of(FORMAT_PARAM, FORMAT_MARKDOWN, CONTENT_KEY, text);
  }

  private static boolean vectorSearchEnabled() {
    return Entity.getSearchRepository().isVectorEmbeddingEnabled()
        && Entity.getSearchRepository().getVectorIndexService() != null;
  }

  /** Runs one include section, converting a failure into a note instead of losing the whole read. */
  private static Object section(Supplier<Object> supplier, String name, String fqn) {
    Object value;
    try {
      value = supplier.get();
    } catch (Exception e) {
      LOG.warn("include={} failed for {}: {}", name, fqn, e.getMessage());
      value = Map.of("unavailable", McpResponseTrim.safeMessage(e));
    }
    return value;
  }

  /**
   * Immediate neighbours, plus whether the graph continues past them. {@code get_entity_lineage} is
   * still the tool for depth and edge detail.
   *
   * <p>Reads two hops once and decides "is there more" from which edges touch the root. Probing
   * each neighbour instead means looking it up under the root's entity type, which fails whenever a
   * neighbour is a different type - a table feeding a dashboard, say.
   */
  private static Map<String, Object> neighbours(IncludeContext ctx) {
    // The subject context applies the caller's domain restrictions
    // (LineageRepository.pruneLineageByDomain). Without it they see neighbours they cannot access.
    SubjectContext subjectContext = getSubjectContext(ctx.securityContext());
    // The reporting overload, so a neighbour removed by domain scope is counted as hidden here too.
    // Reading the plain getByName would report 0 hidden and let the note below claim the graph is
    // complete while domain pruning had already withheld neighbours.
    LineageRepository.DomainPrunedLineage pruned =
        Entity.getLineageRepository()
            .getByNameReportingPrune(
                ctx.entityType(), ctx.fqn(), REACH_DEPTH, REACH_DEPTH, subjectContext);
    EntityLineage lineage = pruned.lineage();
    // Domain pruning only covers domain-restricted subjects. Entity-scoped policies (tags, owners)
    // have to be applied per neighbour too, or this section names assets the caller is denied.
    LineagePermissionFilter.Result filtered =
        new LineagePermissionFilter(ctx.authorizer())
            .filter(ctx.securityContext(), subjectContext, lineage);
    lineage = filtered.lineage();
    int hiddenNodes = filtered.hiddenNodes() + pruned.hiddenNodes();
    UUID root = rootId(lineage, ctx.fqn());
    Map<UUID, EntityReference> index = indexNodes(lineage);
    Map<String, Object> summary = new LinkedHashMap<>();
    addDirection(summary, root, index, lineage.getUpstreamEdges(), true);
    addDirection(summary, root, index, lineage.getDownstreamEdges(), false);
    summary.put(McpResponseTrim.HIDDEN_NODES_KEY, hiddenNodes);
    summary.put(McpResponseTrim.HIDDEN_UNCHECKED_KEY, filtered.hiddenUnchecked());
    summary.put("note", reachNote(continuesAnywhere(summary), filtered, hiddenNodes));
    return summary;
  }

  /** Neighbours whose edge touches the root, and whether any edge in that direction does not. */
  @VisibleForTesting
  static void addDirection(
      Map<String, Object> summary,
      UUID root,
      Map<UUID, EntityReference> index,
      List<Edge> edges,
      boolean upstream) {
    List<String> immediate = new ArrayList<>();
    boolean continues = false;
    for (Edge edge : nullOrEmpty(edges) ? List.<Edge>of() : edges) {
      UUID near = upstream ? edge.getToEntity() : edge.getFromEntity();
      UUID far = upstream ? edge.getFromEntity() : edge.getToEntity();
      if (root.equals(near)) {
        addEndpoint(immediate, index, far);
      } else {
        continues = true;
      }
    }
    summary.put(upstream ? "upstream" : "downstream", immediate);
    summary.put(upstream ? "hasMoreUpstream" : "hasMoreDownstream", continues);
  }

  private static boolean continuesAnywhere(Map<String, Object> summary) {
    return Boolean.TRUE.equals(summary.get("hasMoreUpstream"))
        || Boolean.TRUE.equals(summary.get("hasMoreDownstream"));
  }

  /**
   * The entity's own id, which every reach decision is measured against. Throwing when it is absent
   * lets {@link #section} report it, rather than guessing the flags.
   */
  private static UUID rootId(EntityLineage lineage, String fqn) {
    EntityReference entity = lineage.getEntity();
    if (entity == null || entity.getId() == null) {
      throw new IllegalStateException("Lineage for '" + fqn + "' carries no root entity");
    }
    return entity.getId();
  }

  private static Map<UUID, EntityReference> indexNodes(EntityLineage lineage) {
    Map<UUID, EntityReference> index = new HashMap<>();
    if (!nullOrEmpty(lineage.getNodes())) {
      lineage.getNodes().forEach(node -> index.put(node.getId(), node));
    }
    return index;
  }

  /**
   * Says whether the graph continues past the immediate neighbours. Without it a single upstream is
   * ambiguous between "that is everything" and "that is the first of several hops".
   *
   * <p>Never claims completeness once the permission filter removed something: "nothing lies beyond
   * these" would then be false, and a hidden neighbour is precisely what a reader would act on.
   */
  private static String reachNote(
      boolean continues, LineagePermissionFilter.Result filtered, int hiddenNodes) {
    if (filtered.hiddenUnchecked()) {
      return String.format(
          "Immediate neighbours only. %d neighbour(s) were removed, %d of them beyond the"
              + " authorization limit and never checked, so this is not the complete graph. Use"
              + " get_entity_lineage for an authorized view at a shallower depth.",
          hiddenNodes, filtered.uncheckedNodes());
    }
    if (hiddenNodes > 0) {
      return String.format(
          "Immediate neighbours only, and %d neighbour(s) are hidden from you, so this is not the"
              + " complete graph.",
          hiddenNodes);
    }
    return continues
        ? "Immediate neighbours only, and the graph continues beyond them. Use get_entity_lineage"
            + " for the full depth."
        : "Immediate neighbours only - and this is the complete graph; nothing lies beyond these."
            + " A further get_entity_lineage call would add only edge detail.";
  }

  private static void addEndpoint(List<String> names, Map<UUID, EntityReference> index, UUID id) {
    EntityReference ref = index.get(id);
    if (ref != null
        && ref.getFullyQualifiedName() != null
        && !names.contains(ref.getFullyQualifiedName())) {
      names.add(ref.getFullyQualifiedName());
    }
  }

  /**
   * Test health for the entity's suite. The entity carries the suite reference but not its
   * pass/fail counts, so answering "are the tests passing?" otherwise costs another call.
   */
  private static Object quality(Map<String, Object> entity, IncludeContext ctx) {
    Object suiteRef = entity.get(TEST_SUITE_KEY);
    Object result = Map.of("note", "No test suite is attached to this entity.");
    if (suiteRef instanceof Map<?, ?> ref && ref.get("fullyQualifiedName") != null) {
      String suiteFqn = ref.get("fullyQualifiedName").toString();
      // A test suite is its own entity with its own policies, so being able to see the table it is
      // attached to does not imply the right to read it.
      ctx.authorizer()
          .authorize(
              ctx.securityContext(),
              new OperationContext(Entity.TEST_SUITE, VIEW_ALL),
              new ResourceContext<>(Entity.TEST_SUITE, null, suiteFqn));
      Map<String, Object> suite =
          JsonUtils.getMap(
              Entity.getEntityByName(Entity.TEST_SUITE, suiteFqn, "*", Include.NON_DELETED));
      Map<String, Object> health = new LinkedHashMap<>();
      health.put("testSuite", suiteFqn);
      health.put("summary", withNeverRun(suite.get("summary")));
      // columnTestSummary counts tests per column but does not name them. The suite already has
      // per-test names and statuses, so pass those through instead of forcing another call.
      Object perTest = suite.get("testCaseResultSummary");
      if (perTest instanceof List<?> list && !list.isEmpty()) {
        health.put("tests", list);
      }
      result = health;
    }
    return result;
  }

  /**
   * Resolves certification expiry here too, not only in search hits. This tool used to return
   * {@code expiryDate} as epoch millis next to {@code state: "Confirmed"}, so a lapsed badge read as
   * a live one unless the caller converted the timestamp by hand.
   */
  private static void resolveCertification(Map<String, Object> entity) {
    Object certification = entity.get(CERTIFICATION_KEY);
    if (certification != null) {
      entity.put(
          CERTIFICATION_KEY,
          McpResponseTrim.slimCertification(certification, System.currentTimeMillis()));
    }
  }

  /**
   * Adds the bucket the raw summary cannot express: tests that exist but have never run.
   *
   * <p>The summary counts success/failed/aborted/queued against a total. When nothing has run, every
   * bucket is zero while total is 13 - which reads as "13 tests, no failures, healthy" and is the
   * opposite of the truth.
   */
  @VisibleForTesting
  static Object withNeverRun(Object rawSummary) {
    Object result = rawSummary;
    if (rawSummary instanceof Map<?, ?> summary) {
      Map<String, Object> annotated = new LinkedHashMap<>();
      summary.forEach((key, value) -> annotated.put(String.valueOf(key), value));
      // Queued does not count as executed: a queued test has produced no verdict, so counting it
      // would let a suite that is only waiting to run report neverRun: 0. This also matches
      // AIContextMarkdown.appendCoverageVerdict, so both tools give the same verdict.
      int executed =
          intOf(annotated.get("success"))
              + intOf(annotated.get("failed"))
              + intOf(annotated.get("aborted"));
      int neverRun = Math.max(0, intOf(annotated.get("total")) - executed);
      annotated.put("neverRun", neverRun);
      if (neverRun > 0 && executed == 0) {
        annotated.put(
            McpResponseTrim.MESSAGE_KEY,
            "No test has ever executed on this suite. Zero failures here means unverified, not"
                + " healthy.");
      }
      result = annotated;
    }
    return result;
  }

  private static int intOf(Object value) {
    return value instanceof Number number ? number.intValue() : 0;
  }

  /**
   * Bounds the {@code columns} array so a wide entity (hundreds/thousands of columns) never blows the
   * {@link McpResponseTrim#MAX_RESPONSE_CHARS} cap that would otherwise discard the whole payload.
   * Entity-level fields are always left intact — only columns are windowed. A client-supplied {@code
   * columnLimit}/{@code columnOffset} pages deterministically (opt-in); with no limit, columns are
   * auto-capped to the size budget. Non-column entities (no {@code columns} array) pass through
   * unchanged, and a small response gains no markers so its shape is byte-identical to before.
   */
  @VisibleForTesting
  static Map<String, Object> applyColumnWindow(
      Map<String, Object> cleaned, int columnOffset, int columnLimit) {
    Map<String, Object> result = cleaned;
    if (cleaned.get(COLUMNS_KEY) instanceof List<?> columns && !columns.isEmpty()) {
      result = windowColumns(cleaned, columns, columnOffset, columnLimit);
    }
    return result;
  }

  private static Map<String, Object> windowColumns(
      Map<String, Object> cleaned, List<?> columns, int columnOffset, int columnLimit) {
    int total = columns.size();
    int start = Math.min(columnOffset, total);
    int requestedEnd = columnLimit >= 0 ? Math.min(start + columnLimit, total) : total;
    int overhead = overheadChars(cleaned);
    int end = fitToBudget(overhead, columns, start, requestedEnd);
    boolean forcedOversized = end - start == 1 && columnExceedsBudget(overhead, columns.get(start));
    cleaned.put(COLUMNS_KEY, new ArrayList<>(columns.subList(start, end)));
    annotateWindow(cleaned, total, start, end, forcedOversized);
    return cleaned;
  }

  /**
   * True when a single column plus the entity overhead does not fit the column budget. Used to flag
   * the force-advanced page: the column is still returned in full (content is never cut), but the
   * caller is warned that it may trip the dispatch-level cap so an agent knows to skip past it. The
   * durable fix for genuinely un-representable columns is index-backed sub-column paging.
   */
  private static boolean columnExceedsBudget(int overhead, Object column) {
    long available = (long) (McpResponseTrim.maxResponseChars() * COLUMN_BUDGET_FACTOR) - overhead;
    return McpResponseTrim.serializedLength(column) + 1 > available;
  }

  /** Serialized length of the response with the columns array excluded. */
  private static int overheadChars(Map<String, Object> cleaned) {
    Object savedColumns = cleaned.remove(COLUMNS_KEY);
    int length = McpResponseTrim.serializedLength(cleaned);
    cleaned.put(COLUMNS_KEY, savedColumns);
    return length;
  }

  /**
   * Returns the exclusive end index of the largest column window starting at {@code start} whose
   * serialized size stays within the column budget. When the entity-level overhead alone already
   * exceeds the budget nothing is added and the caller still gets full metadata (better than the
   * empty oversized stub). When the overhead leaves room but a single column at {@code start} is
   * itself larger than the budget, that one column is emitted anyway so a paging client always
   * advances by at least one column instead of re-requesting the same offset forever.
   */
  private static int fitToBudget(int overhead, List<?> columns, int start, int end) {
    long available = (long) (McpResponseTrim.maxResponseChars() * COLUMN_BUDGET_FACTOR) - overhead;
    long used = 0;
    int fitEnd = start;
    for (int i = start; i < end && used <= available; i++) {
      used += McpResponseTrim.serializedLength(columns.get(i)) + 1;
      if (used <= available) {
        fitEnd = i + 1;
      }
    }
    boolean singleColumnOverflowsBudget = fitEnd == start && start < end && available > 0;
    if (singleColumnOverflowsBudget) {
      fitEnd = start + 1;
    }
    return fitEnd;
  }

  private static void annotateWindow(
      Map<String, Object> cleaned, int total, int start, int end, boolean forcedOversized) {
    boolean windowed = start > 0 || end < total || forcedOversized;
    if (windowed) {
      int returned = end - start;
      boolean hasMore = end < total && returned > 0;
      cleaned.put(TOTAL_COLUMNS_KEY, total);
      cleaned.put(RETURNED_COLUMNS_KEY, returned);
      cleaned.put(COLUMN_OFFSET_KEY, start);
      cleaned.put(COLUMNS_TRUNCATED_KEY, Boolean.TRUE);
      cleaned.put(HAS_MORE_COLUMNS_KEY, hasMore);
      cleaned.put(
          COLUMNS_MESSAGE_KEY,
          columnsMessage(total, start, returned, end, hasMore, forcedOversized));
      if (forcedOversized) {
        cleaned.put(OVERSIZED_COLUMN_OFFSET_KEY, start);
      }
    }
  }

  /**
   * Human/LLM-readable window summary. Uses the {@code returnedColumns}/{@code columnOffset} counts
   * rather than an inclusive-vs-exclusive index range so it cannot be misread, and only advertises a
   * next page when one is actually reachable. When a single over-budget column was force-emitted to
   * keep paging moving, warns that the response may hit the size limit and how to skip past it.
   */
  private static String columnsMessage(
      int total, int start, int returned, int end, boolean hasMore, boolean forcedOversized) {
    String message =
        String.format(
            "Returning %d of %d columns starting at columnOffset %d.", returned, total, start);
    if (forcedOversized) {
      message +=
          String.format(
              " The column at columnOffset %d is very large and may exceed the response size limit;"
                  + " if this response was replaced by a size-limit notice, skip it with"
                  + " columnOffset=%d.",
              start, end);
    }
    if (hasMore) {
      message += String.format(" Fetch the next page with columnOffset=%d.", end);
    }
    return message;
  }

  /**
   * Removes verbose index fields and caps entity-specific SQL and code. The map tree comes from a
   * fresh Jackson conversion ({@code JsonUtils.getMap}), so in-place edits never touch the cached
   * entity POJO.
   */
  @VisibleForTesting
  static Map<String, Object> cleanEntityResponse(
      String entityType, Map<String, Object> entityData) {
    Map<String, Object> cleaned = new HashMap<>();
    if (entityData != null) {
      cleaned = new HashMap<>(entityData);
      EXCLUDE_FIELDS.forEach(cleaned::remove);
      McpResponseTrim.VECTOR_NOISE_FIELDS.forEach(cleaned::remove);
      cleaned.computeIfPresent(
          LIFE_CYCLE_KEY, (key, value) -> McpResponseTrim.slimLifeCycle(value));
      trimEntityText(entityType, cleaned, McpResponseTrim.maxResponseChars());
    }
    return cleaned;
  }

  private static void trimEntityText(String entityType, Map<String, Object> entity, int cap) {
    int remaining = (int) Math.min(MAX_ENTITY_TEXT_CHARS, cap * ENTITY_TEXT_BUDGET_FACTOR);
    int perField =
        Entity.DASHBOARD_DATA_MODEL.equals(entityType)
            ? remaining
            : (int) Math.min(MAX_TEXT_FIELD_CHARS, cap * TEXT_FIELD_BUDGET_FACTOR);
    for (TextField field : CAPPED_TEXT_FIELDS.getOrDefault(entityType, List.of())) {
      Object target = field.path().size() == 1 ? entity : entity.get(field.path().getFirst());
      if (target instanceof Map<?, ?>) {
        remaining -= trimTextField(castMap(target), field, Math.min(perField, remaining));
      } else if (target instanceof List<?> items) {
        for (Object item : items) {
          if (item instanceof Map<?, ?>) {
            remaining -= trimTextField(castMap(item), field, Math.min(perField, remaining));
          }
        }
      }
    }
  }

  private static int trimTextField(Map<String, Object> target, TextField field, int cap) {
    String key = field.path().getLast();
    int used = 0;
    if (target.get(key) instanceof String value) {
      int end = 0;
      while (end < value.length() && used < cap) {
        int codePoint = value.codePointAt(end);
        int width = Character.charCount(codePoint);
        int escape = codePoint < JSON_ASCII_ESCAPES.length ? JSON_ASCII_ESCAPES[codePoint] : 0;
        int escapedWidth = escape == 0 ? width : escape < 0 ? 6 : 2;
        if (used + escapedWidth > cap) {
          break;
        }
        used += escapedWidth;
        end += width;
      }
      if (end < value.length()) {
        target.put(key, McpResponseTrim.truncate(value, end));
        target.put(field.flag(), Boolean.TRUE);
      }
    }
    return used;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> castMap(Object value) {
    return (Map<String, Object>) value;
  }

  @Override
  public Map<String, Object> execute(
      Authorizer authorizer,
      Limits limits,
      CatalogSecurityContext securityContext,
      Map<String, Object> params)
      throws IOException {
    throw new UnsupportedOperationException("GetEntityTool does not requires limit validation.");
  }
}
