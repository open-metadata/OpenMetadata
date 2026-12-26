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

import static org.openmetadata.common.utils.CommonUtil.listOrEmpty;
import static org.openmetadata.common.utils.CommonUtil.nullOrEmpty;

import com.google.common.collect.Iterators;
import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.text.StringEscapeUtils;
import org.openmetadata.schema.EntityInterface;
import org.openmetadata.schema.api.data.MetricExpression;
import org.openmetadata.schema.entity.context.ContextMemory;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.entity.data.Page;
import org.openmetadata.schema.entity.data.PageType;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.tests.TestSuite;
import org.openmetadata.schema.tests.type.TestSummary;
import org.openmetadata.schema.type.AIContext;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnJoin;
import org.openmetadata.schema.type.ColumnLineage;
import org.openmetadata.schema.type.ColumnProfile;
import org.openmetadata.schema.type.DataModel;
import org.openmetadata.schema.type.Edge;
import org.openmetadata.schema.type.EntityLineage;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.EntityStatus;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.JoinedWith;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.PartitionColumnDetails;
import org.openmetadata.schema.type.Relationship;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.schema.type.TableData;
import org.openmetadata.schema.type.TableJoins;
import org.openmetadata.schema.type.TablePartition;
import org.openmetadata.schema.type.TableProfile;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.aicontext.AssetContext;
import org.openmetadata.schema.type.aicontext.ColumnProfileSummary;
import org.openmetadata.schema.type.aicontext.ConceptContext;
import org.openmetadata.schema.type.aicontext.DataQuality;
import org.openmetadata.schema.type.aicontext.FieldContext;
import org.openmetadata.schema.type.aicontext.ForeignKey;
import org.openmetadata.schema.type.aicontext.GenericAssetContext;
import org.openmetadata.schema.type.aicontext.JoinHint;
import org.openmetadata.schema.type.aicontext.KnowledgeItem;
import org.openmetadata.schema.type.aicontext.LineageEdgeContext;
import org.openmetadata.schema.type.aicontext.Observability;
import org.openmetadata.schema.type.aicontext.TableContext;
import org.openmetadata.schema.type.aicontext.TableDataModel;
import org.openmetadata.schema.utils.JsonUtils;
import org.openmetadata.service.Entity;
import org.openmetadata.service.authoring.ArticleMarkdownService;
import org.openmetadata.service.jdbi3.ContextFileRepository;
import org.openmetadata.service.jdbi3.CoreRelationshipDAOs.EntityRelationshipRecord;
import org.openmetadata.service.jdbi3.MetricRepository;
import org.openmetadata.service.jdbi3.TableRepository;
import org.openmetadata.service.lineage.LineagePermissionFilter;
import org.openmetadata.service.resources.context.ContextMemoryVisibility;
import org.openmetadata.service.resources.drive.ContextFileVisibility;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.vector.PageBodyTextContributor;
import org.openmetadata.service.search.vector.VectorIndexService;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.DefaultAuthorizer;
import org.openmetadata.service.security.ViewPermissionFilter;
import org.openmetadata.service.security.policyevaluator.OperationContext;
import org.openmetadata.service.security.policyevaluator.ResourceContext;
import org.openmetadata.service.security.policyevaluator.SubjectContext;

/**
 * Assembles the {@link AIContext} (Context Profile) for a data asset: the common knowledge envelope
 * (attached glossary terms and Context Center articles) that applies to every entity type, plus the
 * type-specific structural {@link AssetContext} (schema, primary/foreign keys, frequent joins for
 * tables). It is the server-side core behind the {@code get_asset_context} MCP
 * tool and REST endpoint, so any agent can pull an asset's full context in a single call.
 *
 * <p>The structural transforms ({@link #buildTableContext}, {@link #extractForeignKeys}, etc.) are
 * pure functions of the already-fetched entity and are unit tested directly. The relationship
 * resolvers ({@link #resolveGlossaryTerms}, {@link #resolveArticles}) read from repositories and are
 * exercised by integration tests.
 */
@Slf4j
public class AIContextBuilder {
  private static final int MAX_KNOWLEDGE_ITEMS = 50;
  private static final int MAX_RELATED_METRIC_LOOKAHEAD_BATCHES = 2;
  private static final int MAX_ARTICLES = 20;

  /** Bounds the batch of attached pills loaded to find {@link #MAX_ARTICLES} usable ones. */
  private static final int MAX_PILLS_SCANNED = 100;

  private static final int MAX_JOIN_HINTS = 25;
  static final int MAX_SAMPLE_ROWS = 10;
  static final int MAX_COLUMN_MAPPINGS_PER_EDGE = 25;

  /** Upper bound on the model SQL inlined into a table's data-model context, in characters. */
  static final int MAX_DATA_MODEL_SQL_CHARS = 4000;

  private static final String TABLE_FIELDS =
      "columns,tableConstraints,joins,tablePartition,tags,testSuite,dataModel";
  private static final String DEFAULT_FIELDS = "tags";

  /** Total characters of knowledge-item content allowed in one bundle before degradation. */
  static final int DEFAULT_KNOWLEDGE_BUDGET_CHARS = 8000;

  /** Hard per-item content ceiling: a single item never inlines more than this, budget aside. */
  static final int MAX_ITEM_CHARS = 1500;

  /** Length of the lead excerpt substituted for an item that does not fit in full. */
  static final int EXCERPT_CHARS = 800;

  /** Below this remaining budget an item is emitted as a reference (content omitted). */
  private static final int MIN_EXCERPT_CHARS = 120;

  /** Max markdown headings surfaced in a structural preview's "Sections:" outline. */
  private static final int MAX_OUTLINE_HEADINGS = 8;

  /** Max query-relevant vector lookups per bundle; items beyond it use the structural preview. */
  private static final int MAX_QUERY_EXCERPTS = 5;

  /** Lets an article excerpt skip image-only hits within one bounded vector lookup. */
  private static final int ARTICLE_EXCERPT_CANDIDATES = 3;

  /** Max upstream edges whose data-quality standing is checked for staleness stamping. */
  static final int MAX_UPSTREAM_DQ_CHECKS = 3;

  private final String entityType;
  private final String fqn;
  private Authorizer authorizer;
  private boolean includeMetricSemantics;
  private SecurityContext securityContext;
  private int knowledgeBudgetChars = DEFAULT_KNOWLEDGE_BUDGET_CHARS;
  private String query;
  private int queryExcerptsRemaining = MAX_QUERY_EXCERPTS;
  private Long assetUpdatedAt;
  private DataQuality assetDataQuality;
  private EntityLineage lineage;
  private List<Edge> upstreamEdgeList;
  private DataQuality upstreamDataQuality;
  private boolean upstreamDataQualityResolved;

  public AIContextBuilder(String entityType, String fqn) {
    this.entityType = entityType;
    this.fqn = fqn;
  }

  /**
   * Supply the user's question to find a relevant excerpt from the per-chunk embeddings (issue
   * #4789). Truncated items use a structural preview when the question is absent, vector search is
   * unavailable, or the search supplies no usable passage.
   */
  public AIContextBuilder withQuery(String query) {
    this.query = nullOrEmpty(query) ? null : query;
    return this;
  }

  /**
   * Override the total knowledge-content budget for this bundle. Values below one item's excerpt
   * are floored to {@link #EXCERPT_CHARS} so at least the first item still carries a lead.
   */
  public AIContextBuilder withKnowledgeBudget(int budgetChars) {
    this.knowledgeBudgetChars = Math.max(budgetChars, EXCERPT_CHARS);
    return this;
  }

  /** Structured JSON opts into metric semantics; legacy Markdown keeps its full knowledge budget. */
  public AIContextBuilder withMetricSemantics(final boolean include) {
    this.includeMetricSemantics = include;
    return this;
  }

  /**
   * Supply the caller's security context so the (permission-masked) latest profile can be loaded
   * into the observability section. When absent, observability still includes data-quality
   * standing but omits the profiled column shape.
   */
  public AIContextBuilder withSecurity(Authorizer authorizer, SecurityContext securityContext) {
    this.authorizer = authorizer;
    this.securityContext = securityContext;
    return this;
  }

  public AIContext build() {
    EntityInterface<?> entity =
        Entity.getEntityByName(entityType, fqn, fieldsFor(entityType), Include.NON_DELETED);
    return buildForEntity(entity);
  }

  List<EntityReference> lineageNodes() {
    return lineage == null ? List.of() : listOrEmpty(lineage.getNodes());
  }

  AIContext buildForEntity(EntityInterface<?> entity) {
    EntityLineage lineage = fetchLineage(entity);
    List<LineageEdgeContext> upstreamEdges = edgeContexts(lineage, true);
    List<LineageEdgeContext> downstreamEdges = edgeContexts(lineage, false);
    DataQuality dataQuality = resolveDataQuality(entity);
    this.assetUpdatedAt = entity.getUpdatedAt();
    this.assetDataQuality = dataQuality;
    this.lineage = lineage;
    this.upstreamEdgeList = lineage == null ? null : lineage.getUpstreamEdges();
    final ResolvedMetrics resolvedMetrics = resolveMetrics(entity);
    AIContext context =
        new AIContext()
            .withId(entity.getId())
            .withName(entity.getName())
            .withFullyQualifiedName(entity.getFullyQualifiedName())
            .withEntityType(entityType)
            .withService(serviceRef(entity))
            .withServiceType(serviceType(entity))
            .withDisplayName(entity.getDisplayName())
            .withDescription(unescapeRichText(entity.getDescription()))
            .withResource(entity.getHref())
            .withTags(extractClassificationTags(entity))
            .withGlossaryTerms(resolveGlossaryTerms(entity))
            .withArticles(resolveArticles(entity))
            .withMetrics(resolvedMetrics.items())
            .withUpstream(edgeFqns(upstreamEdges))
            .withUpstreamEdges(upstreamEdges)
            .withDownstream(edgeFqns(downstreamEdges))
            .withDownstreamEdges(downstreamEdges)
            .withObservability(resolveObservability(entity, dataQuality))
            .withGeneratedAt(System.currentTimeMillis());
    context.withAssetContext(buildAssetContext(entity, resolvedMetrics, context.getArticles()));
    applyKnowledgeBudget(context);
    return context;
  }

  /**
   * Bounds the total knowledge-item content so a bundle can't overwhelm an LLM context window.
   * Structured metric semantics draw from the same budget first when requested. Knowledge
   * definitions come next (glossary, metrics — short and high-value), then attached articles and
   * pills (potentially long). Each item is kept in full when it fits under the per-item ceiling and
   * the remaining budget, degraded to a lead excerpt when it doesn't, and finally reduced to a
   * reference (content omitted) once the budget is exhausted. Truncated items carry
   * {@code contentTruncated=true} so the agent knows to fetch the full body via
   * {@code get_entity_details(include=["content"])}.
   */
  void applyKnowledgeBudget(AIContext context) {
    int remaining = knowledgeBudgetChars - fitMetricSemantics(context);
    remaining = fitItems(context.getGlossaryTerms(), remaining);
    if (context.getAssetContext() != null && context.getAssetContext().getTable() != null) {
      for (FieldContext field : listOrEmpty(context.getAssetContext().getTable().getColumns())) {
        remaining = fitItems(field.getGlossaryTerms(), remaining);
      }
    }
    remaining = fitItems(context.getMetrics(), remaining);
    remaining = fitItems(context.getArticles(), remaining);
    logDegradation(context);
  }

  private int fitMetricSemantics(final AIContext context) {
    final GenericAssetContext generic =
        context.getAssetContext() == null ? null : context.getAssetContext().getGeneric();
    if (generic == null) {
      return 0;
    }
    if (!includeMetricSemantics) {
      generic
          .withDimensions(null)
          .withMeasures(null)
          .withFilters(null)
          .withRelatedMetrics(null)
          .withSemanticFieldsTruncated(null);
      return 0;
    }
    final boolean inheritedTruncation = Boolean.TRUE.equals(generic.getSemanticFieldsTruncated());
    final GenericAssetContext fitted = fitMetricProjection(generic, inheritedTruncation);
    generic
        .withFilters(fitted.getFilters())
        .withRelatedMetrics(fitted.getRelatedMetrics())
        .withDimensions(fitted.getDimensions())
        .withMeasures(fitted.getMeasures())
        .withSemanticFieldsTruncated(fitted.getSemanticFieldsTruncated());
    return metricSemanticChars(generic);
  }

  private GenericAssetContext fitMetricProjection(
      final GenericAssetContext input, final boolean includeMarker) {
    final MetricContextBudget budget =
        new MetricContextBudget(knowledgeBudgetChars, MAX_KNOWLEDGE_ITEMS, includeMarker);
    final GenericAssetContext result =
        new GenericAssetContext()
            .withFilters(
                budget.takeAll("filters", listOrEmpty(input.getFilters()), JsonUtils::pojoToJson))
            .withRelatedMetrics(
                budget.take(
                    "relatedMetrics",
                    listOrEmpty(input.getRelatedMetrics()),
                    JsonUtils::pojoToJson))
            .withDimensions(
                budget.take(
                    "dimensions", listOrEmpty(input.getDimensions()), JsonUtils::pojoToJson))
            .withMeasures(
                budget.take("measures", listOrEmpty(input.getMeasures()), JsonUtils::pojoToJson));
    if (budget.truncated() && !includeMarker) {
      return fitMetricProjection(input, true);
    }
    return result.withSemanticFieldsTruncated(budget.markerFits() ? Boolean.TRUE : null);
  }

  static int metricSemanticChars(final GenericAssetContext generic) {
    if (generic.getDimensions() == null
        && generic.getMeasures() == null
        && generic.getFilters() == null
        && generic.getRelatedMetrics() == null
        && generic.getSemanticFieldsTruncated() == null) {
      return 0;
    }
    return JsonUtils.pojoToJson(
            new GenericAssetContext()
                .withFields(null)
                .withSourceAssets(null)
                .withDimensions(generic.getDimensions())
                .withMeasures(generic.getMeasures())
                .withFilters(generic.getFilters())
                .withRelatedMetrics(generic.getRelatedMetrics())
                .withSemanticFieldsTruncated(generic.getSemanticFieldsTruncated()))
        .length();
  }

  private int fitItems(List<KnowledgeItem> items, int remaining) {
    int budget = remaining;
    for (KnowledgeItem item : listOrEmpty(items)) {
      budget = fitItem(item, budget);
    }
    return budget;
  }

  private int fitItem(KnowledgeItem item, int remaining) {
    String content = item.getContent();
    int budget = remaining;
    if (!nullOrEmpty(content)) {
      // Stale items render a trust cue next to their excerpt in Compact Markdown; the cue's exact
      // rendered length is charged to the shared budget so later items can never overrun it.
      int cueChars =
          Boolean.TRUE.equals(item.getStale()) ? AIContextMarkdown.staleCue(item).length() : 0;
      int effective = remaining - cueChars;
      if (content.length() <= MAX_ITEM_CHARS && content.length() <= effective) {
        budget = remaining - content.length() - cueChars;
      } else if (effective >= MIN_EXCERPT_CHARS) {
        String lead = buildExcerpt(item, content, Math.min(EXCERPT_CHARS, effective));
        item.withContent(lead).withContentTruncated(true);
        budget = remaining - lead.length() - cueChars;
      } else {
        // Budget exhausted: content is omitted, and with it the cue (the cue renders only
        // alongside visible content, see AIContextMarkdown) — so nothing is charged.
        item.withContent(null).withContentTruncated(true);
      }
    }
    return budget;
  }

  /**
   * The excerpt shown for a truncated item: the query-relevant chunk when a question is set and the
   * item is embedded, otherwise a structural preview (lead paragraph + heading outline) that lets an
   * agent judge relevance far better than an arbitrary positional cut.
   */
  private String buildExcerpt(KnowledgeItem item, String content, int limit) {
    String result = null;
    if (query != null && queryExcerptsRemaining > 0) {
      // Count the attempt (not just hits) so total vector round-trips per bundle stay bounded.
      queryExcerptsRemaining--;
      result = queryRelevantExcerpt(item, limit);
    }
    if (result == null) {
      result = structuralPreview(content, limit);
    }
    return result;
  }

  /**
   * The caller for memory visibility, null when this builder was given no usable security context. A
   * knowledge item may be a context memory, whose excerpt is only retrievable with a subject. The
   * principal check mirrors {@link ContextMemoryVisibility#enforceVisibility}: {@link
   * DefaultAuthorizer#getSubjectContext} throws without one.
   */
  private SubjectContext subjectContextOrNull() {
    SubjectContext subject = null;
    if (securityContext != null && securityContext.getUserPrincipal() != null) {
      subject = DefaultAuthorizer.getSubjectContext(securityContext);
    }
    return subject;
  }

  /** Best readable article hit or the top hit for other knowledge items, or null when absent. */
  private String queryRelevantExcerpt(KnowledgeItem item, int limit) {
    String result = null;
    try {
      SearchRepository search = Entity.getSearchRepository();
      VectorIndexService vectorService = search.getVectorIndexService();
      if (item.getType() != null && vectorService != null && search.isVectorEmbeddingEnabled()) {
        String passage =
            item.getType() == KnowledgeItem.Type.PAGE
                ? queryPagePassage(vectorService, item.getId())
                : queryKnowledgePassage(vectorService, item);
        result = excerpt(passage, limit);
      }
    } catch (Exception e) {
      LOG.debug(
          "AIContext: query-relevant excerpt failed for {}: {}",
          item.getFullyQualifiedName(),
          e.getMessage());
    }
    return result;
  }

  private String queryPagePassage(VectorIndexService vectorService, UUID pageId) {
    Page page = Entity.getEntity(Entity.PAGE, pageId, "", Include.NON_DELETED);
    boolean isArticle = page.getPageType() != PageType.QUICK_LINK;
    List<String> passages =
        vectorService.searchChunksByParent(
            pageId.toString(),
            query,
            isArticle ? ARTICLE_EXCERPT_CANDIDATES : 1,
            subjectContextOrNull());
    return isArticle
        ? PageBodyTextContributor.firstReadableArticleBody(page, passages)
        : firstPassage(passages);
  }

  private String queryKnowledgePassage(VectorIndexService vectorService, KnowledgeItem item) {
    EntityReference reference =
        Entity.getEntityReferenceByName(
            item.getType().value(), item.getFullyQualifiedName(), Include.NON_DELETED);
    return firstPassage(
        vectorService.searchChunksByParent(
            reference.getId().toString(), query, 1, subjectContextOrNull()));
  }

  private static String firstPassage(List<String> passages) {
    return nullOrEmpty(passages) ? null : passages.getFirst();
  }

  /**
   * A relevance-judgeable preview of long content: the lead paragraph plus a {@code Sections:}
   * outline of the body's markdown headings, so an agent sees what the document covers (not just
   * its opening) before deciding to fetch the full body. The result never exceeds {@code limit}:
   * when the outline alone fills the share, it is rendered bounded and the lead is elided, so the
   * item's exact-length budget charge in {@link #fitItem} can never go negative.
   */
  static String structuralPreview(String content, int limit) {
    if (nullOrEmpty(content)) {
      return "";
    }
    List<String> headings = extractHeadings(content);
    String outline =
        headings.size() >= 2
            ? "\n\nSections: " + String.join(" · ", capList(headings, MAX_OUTLINE_HEADINGS))
            : "";
    String result;
    if (outline.length() >= limit) {
      result = excerpt(outline.strip(), limit);
    } else {
      result = excerpt(leadParagraph(content), limit - outline.length()) + outline;
    }
    return result;
  }

  private static List<String> extractHeadings(String content) {
    List<String> headings = new ArrayList<>();
    for (String line : content.split("\n")) {
      String trimmed = line.strip();
      if (trimmed.startsWith("#")) {
        String heading = trimmed.replaceFirst("^#+\\s*", "").strip();
        if (!heading.isEmpty()) {
          headings.add(heading);
        }
      }
    }
    return headings;
  }

  /** First non-empty, non-heading paragraph of the body (falls back to the whole content). */
  private static String leadParagraph(String content) {
    String result = content;
    for (String paragraph : content.strip().split("\n\\s*\n")) {
      String candidate = paragraph.strip();
      if (!candidate.isEmpty() && !candidate.startsWith("#")) {
        result = candidate;
        break;
      }
    }
    return result;
  }

  /**
   * A lead excerpt bounded to {@code limit} characters, cut on a word boundary. The ellipsis is
   * counted inside the limit so budget accounting that charges {@code excerpt.length()} can never
   * overrun the share it was sized against, and a non-positive limit yields an empty excerpt
   * (the structural-preview path passes 0 when its heading outline consumes the whole allowance).
   */
  static String excerpt(String content, int limit) {
    if (content == null) {
      return null;
    }
    if (limit <= 0) {
      return "";
    }
    String result = content;
    if (content.length() > limit) {
      int boundary = content.lastIndexOf(' ', limit - 1);
      int cut = boundary < limit / 2 ? limit - 1 : boundary;
      result = content.substring(0, cut).stripTrailing() + "…";
    }
    return result;
  }

  private void logDegradation(AIContext context) {
    long truncated =
        Stream.of(context.getGlossaryTerms(), context.getMetrics(), context.getArticles())
            .flatMap(items -> listOrEmpty(items).stream())
            .filter(item -> Boolean.TRUE.equals(item.getContentTruncated()))
            .count();
    if (truncated > 0) {
      LOG.debug(
          "AIContext {}: {} knowledge item(s) truncated/omitted to fit the {}-char budget",
          fqn,
          truncated,
          knowledgeBudgetChars);
    }
  }

  /**
   * The asset's owning-service reference (id, name, type), so a caller can execute queries against
   * the right service without re-fetching the entity. Tables only for now — the type that backs the
   * analytics/SQL-generation path.
   */
  static EntityReference serviceRef(EntityInterface<?> entity) {
    return entity instanceof Table table ? table.getService() : null;
  }

  static String serviceType(EntityInterface<?> entity) {
    String serviceType = null;
    if (entity instanceof Table table && table.getServiceType() != null) {
      serviceType = table.getServiceType().value();
    }
    return serviceType;
  }

  private Observability resolveObservability(EntityInterface<?> entity, DataQuality dataQuality) {
    Observability observability = null;
    if (entity instanceof Table) {
      observability = new Observability().withDataQuality(dataQuality);
      applyProfile(observability, entity);
      if (isEmpty(observability)) {
        observability = null;
      }
    }
    return observability;
  }

  private static boolean isEmpty(Observability observability) {
    return observability.getDataQuality() == null
        && observability.getRowCount() == null
        && nullOrEmpty(observability.getColumnProfiles());
  }

  private void applyProfile(Observability observability, EntityInterface<?> entity) {
    if (authorizer != null
        && securityContext != null
        && canViewKnowledge(
            Entity.TABLE, entity.getFullyQualifiedName(), MetadataOperation.VIEW_DATA_PROFILE)) {
      try {
        TableRepository repository = (TableRepository) Entity.getEntityRepository(Entity.TABLE);
        Table profiled =
            repository.getLatestTableProfile(
                entity.getFullyQualifiedName(), true, authorizer, securityContext);
        populateProfile(observability, profiled);
      } catch (Exception e) {
        LOG.warn("AIContext: failed to load profile for {}: {}", fqn, e.getMessage());
      }
    }
  }

  static void populateProfile(Observability observability, Table profiled) {
    TableProfile profile = profiled.getProfile();
    if (profile != null) {
      observability
          .withRowCount(profile.getRowCount())
          .withProfiledAt(profile.getTimestamp())
          .withProfileSample(profile.getProfileSample())
          .withProfileSampleType(
              profile.getProfileSampleType() == null
                  ? null
                  : profile.getProfileSampleType().value());
    }
    List<ColumnProfileSummary> columnProfiles =
        listOrEmpty(profiled.getColumns()).stream()
            .filter(column -> column.getProfile() != null)
            .map(AIContextBuilder::toColumnProfileSummary)
            .toList();
    if (!columnProfiles.isEmpty()) {
      observability.withColumnProfiles(columnProfiles);
    }
  }

  private static ColumnProfileSummary toColumnProfileSummary(Column column) {
    ColumnProfile columnProfile = column.getProfile();
    return new ColumnProfileSummary()
        .withName(column.getName())
        .withNullProportion(columnProfile.getNullProportion())
        .withUniqueProportion(columnProfile.getUniqueProportion())
        .withDistinctCount(columnProfile.getDistinctCount())
        .withMin(toStringOrNull(columnProfile.getMin()))
        .withMax(toStringOrNull(columnProfile.getMax()))
        .withMean(columnProfile.getMean())
        .withMedian(columnProfile.getMedian())
        .withCardinalityDistribution(columnProfile.getCardinalityDistribution());
  }

  private DataQuality resolveDataQuality(EntityInterface<?> entity) {
    DataQuality dataQuality = null;
    if (entity instanceof Table table) {
      EntityReference testSuiteRef = table.getTestSuite();
      if (testSuiteRef != null) {
        try {
          TestSuite testSuite = Entity.getEntity(testSuiteRef, "summary", Include.NON_DELETED);
          dataQuality = toDataQuality(testSuite.getSummary());
        } catch (Exception e) {
          LOG.warn("AIContext: failed to load data quality for {}: {}", fqn, e.getMessage());
        }
      }
    }
    return dataQuality;
  }

  /**
   * Data-quality standing of the asset's direct upstream, lazily computed once per bundle and
   * capped at {@link #MAX_UPSTREAM_DQ_CHECKS} edges. Returns a minimal {@link DataQuality} carrying
   * the first upstream's failed-test count, or null when no checked upstream is failing. A pill
   * describing data that is currently failing its tests is a trust signal, not a content change.
   */
  private DataQuality upstreamDataQuality() {
    if (upstreamDataQualityResolved) {
      return upstreamDataQuality;
    }
    upstreamDataQualityResolved = true;
    // Upstream test status is caller-relative: without a caller to authorize there is nobody to
    // check VIEW_TESTS for, so the signal is not computed rather than disclosed. The only caller
    // without security is persona materialization (PersonaContextBuilder builds shared, persona-
    // keyed documents — threading a requester in would bake one member's permissions into
    // everyone's cached doc), and persona docs exclude pills anyway, so the stamped value would be
    // discarded; the guard still removes the unauthorized upstream reads that computation performs.
    if (authorizer == null || securityContext == null) {
      return null;
    }
    Map<UUID, EntityReference> nodeRefs = new HashMap<>();
    for (EntityReference node : listOrEmpty(lineage == null ? null : lineage.getNodes())) {
      nodeRefs.put(node.getId(), node);
    }
    int checked = 0;
    for (Edge edge : listOrEmpty(upstreamEdgeList)) {
      if (checked >= MAX_UPSTREAM_DQ_CHECKS) {
        break;
      }
      EntityReference ref = nodeRefs.get(edge.getFromEntity());
      if (ref == null || !Entity.TABLE.equals(ref.getType())) {
        continue;
      }
      // Being allowed to view this asset does not imply access to its upstreams. The only datum
      // read from the upstream is its test-suite summary, which the platform field-gates behind
      // VIEW_TESTS (TableResource), so VIEW_BASIC is not sufficient. The asset's own DQ needs no
      // such check on the direct path: AI-context endpoints require VIEW_ALL on the requested
      // asset, which subsumes VIEW_TESTS. Persona documents are different — they are admin-curated
      // shared artifacts whose boundary is the persona's rule set, not a requesting caller — which
      // is exactly why the caller-relative upstream signal above is suppressed there.
      if (!canViewKnowledge(
          Entity.TABLE, ref.getFullyQualifiedName(), MetadataOperation.VIEW_TESTS)) {
        continue;
      }
      checked++;
      try {
        Table upstream = (Table) Entity.getEntity(ref, "testSuite", Include.NON_DELETED);
        if (upstream.getTestSuite() != null) {
          TestSuite suite =
              Entity.getEntity(upstream.getTestSuite(), "summary", Include.NON_DELETED);
          TestSummary summary = suite.getSummary();
          if (summary != null && summary.getFailed() != null && summary.getFailed() > 0) {
            upstreamDataQuality = new DataQuality().withFailed(summary.getFailed());
            break;
          }
        }
      } catch (Exception e) {
        LOG.warn(
            "AIContext: failed to load upstream data quality for {}: {}",
            ref.getName(),
            e.getMessage());
      }
    }
    return upstreamDataQuality;
  }

  /**
   * Read-time trust stamping (issue #32260): a knowledge item is marked stale when the asset it is
   * attached to was updated after the knowledge was last touched, or when the asset's (or a direct
   * upstream's) data-quality tests are failing. Purely informational — never removes the item —
   * so agents can weigh the signal instead of silently losing context.
   */
  static void stampStaleness(
      KnowledgeItem item,
      Long knowledgeUpdatedAt,
      Long assetUpdatedAt,
      DataQuality assetDataQuality,
      DataQuality upstreamDataQuality) {
    List<String> reasons = new ArrayList<>();
    if (knowledgeUpdatedAt != null
        && assetUpdatedAt != null
        && assetUpdatedAt > knowledgeUpdatedAt) {
      reasons.add("assetUpdatedAfterKnowledge");
    }
    if (isFailing(assetDataQuality)) {
      reasons.add("dataQualityFailing");
    }
    if (isFailing(upstreamDataQuality)) {
      reasons.add("upstreamDataQualityFailing");
    }
    if (!reasons.isEmpty()) {
      item.withStale(true).withStaleReasons(reasons);
    }
  }

  private static boolean isFailing(DataQuality dataQuality) {
    return dataQuality != null && dataQuality.getFailed() != null && dataQuality.getFailed() > 0;
  }

  static DataQuality toDataQuality(TestSummary summary) {
    DataQuality dataQuality = null;
    if (summary != null) {
      dataQuality =
          new DataQuality()
              .withTotal(summary.getTotal())
              .withPassed(summary.getSuccess())
              .withFailed(summary.getFailed())
              .withAborted(summary.getAborted());
    }
    return dataQuality;
  }

  private static String toStringOrNull(Object value) {
    return value == null ? null : String.valueOf(value);
  }

  /**
   * Depth-1 lineage of the asset. Being allowed to view this asset does not imply access to its
   * neighbours, and the lineage section names each of them with the columns mapped on the edge, so
   * with a caller the graph gets the same domain prune and per-node VIEW_BASIC filter as the lineage
   * API and the MCP lineage section. A failure in either step leaves the section empty rather than
   * unfiltered. Server-internal callers (persona materialization) have nobody to authorize and read
   * the graph as is, like the other caller-relative checks in this builder.
   */
  EntityLineage fetchLineage(EntityInterface<?> entity) {
    EntityLineage lineage = null;
    try {
      String id = entity.getId().toString();
      if (authorizer == null || securityContext == null) {
        lineage = Entity.getLineageRepository().get(entityType, id, 1, 1);
      } else {
        SubjectContext subjectContext = DefaultAuthorizer.getSubjectContext(securityContext);
        EntityLineage scoped =
            Entity.getLineageRepository().get(entityType, id, 1, 1, subjectContext);
        lineage =
            new LineagePermissionFilter(authorizer)
                .filter(securityContext, subjectContext, scoped)
                .lineage();
      }
    } catch (Exception e) {
      LOG.warn("AIContext: failed to fetch lineage for {}: {}", fqn, e.getMessage());
    }
    return lineage;
  }

  static List<LineageEdgeContext> edgeContexts(EntityLineage lineage, boolean upstream) {
    List<LineageEdgeContext> contexts = new ArrayList<>();
    if (lineage != null) {
      Map<UUID, String> nodeFqn = nodeFqnMap(lineage);
      List<Edge> edges = upstream ? lineage.getUpstreamEdges() : lineage.getDownstreamEdges();
      for (Edge edge : listOrEmpty(edges)) {
        String nodeFullyQualifiedName =
            nodeFqn.get(upstream ? edge.getFromEntity() : edge.getToEntity());
        if (nodeFullyQualifiedName != null) {
          contexts.add(edgeContext(nodeFullyQualifiedName, edge));
        }
      }
    }
    return contexts;
  }

  private static LineageEdgeContext edgeContext(String fullyQualifiedName, Edge edge) {
    List<ColumnLineage> columns = edgeColumns(edge);
    boolean columnsTruncated = columns != null && columns.size() > MAX_COLUMN_MAPPINGS_PER_EDGE;
    return new LineageEdgeContext()
        .withFullyQualifiedName(fullyQualifiedName)
        .withColumns(columns == null ? null : capList(columns, MAX_COLUMN_MAPPINGS_PER_EDGE))
        .withColumnsTruncated(columnsTruncated ? Boolean.TRUE : null);
  }

  private static List<String> edgeFqns(List<LineageEdgeContext> edges) {
    return listOrEmpty(edges).stream().map(LineageEdgeContext::getFullyQualifiedName).toList();
  }

  private static List<ColumnLineage> edgeColumns(Edge edge) {
    List<ColumnLineage> columns = null;
    LineageDetails lineageDetails = edge.getLineageDetails();
    if (lineageDetails != null && !nullOrEmpty(lineageDetails.getColumnsLineage())) {
      columns = lineageDetails.getColumnsLineage();
    }
    return columns;
  }

  private static Map<UUID, String> nodeFqnMap(EntityLineage lineage) {
    Map<UUID, String> nodeFqn = new HashMap<>();
    for (EntityReference node : listOrEmpty(lineage.getNodes())) {
      nodeFqn.put(node.getId(), node.getFullyQualifiedName());
    }
    return nodeFqn;
  }

  private static String fieldsFor(String entityType) {
    String result;
    result =
        switch (entityType) {
          case Entity.TABLE -> TABLE_FIELDS;
          case Entity.GLOSSARY_TERM -> "tags,relatedTerms,synonyms";
          case Entity.METRIC -> "tags,relatedMetrics";
          default -> supportsTags(entityType) ? DEFAULT_FIELDS : "";
        };
    return result;
  }

  /**
   * Not every entity type carries tags (e.g. user, team) — requesting the field would fail the
   * fetch. This keeps the generic context path safe for the full entity surface.
   */
  private static boolean supportsTags(String entityType) {
    boolean supported = false;
    try {
      supported =
          Entity.getEntityRepository(entityType).getAllowedFields().contains(Entity.FIELD_TAGS);
    } catch (Exception e) {
      LOG.debug("AIContext: cannot resolve repository for {}: {}", entityType, e.getMessage());
    }
    return supported;
  }

  private List<KnowledgeItem> resolveGlossaryTerms(EntityInterface<?> entity) {
    List<KnowledgeItem> items = new ArrayList<>();
    for (String termFqn : capped(collectAssetGlossaryFqns(entity), MAX_KNOWLEDGE_ITEMS)) {
      KnowledgeItem item = toGlossaryKnowledgeItem(termFqn);
      if (item != null) {
        items.add(item);
      }
    }
    return items;
  }

  /**
   * Asset-level terms only: the single-asset envelope carries column terms on their fields
   * instead.
   */
  static Set<String> collectAssetGlossaryFqns(EntityInterface<?> entity) {
    Set<String> fqns = new LinkedHashSet<>();
    addGlossaryFqns(entity.getTags(), fqns);
    return fqns;
  }

  /**
   * Asset and (nested) column terms, for the attached-knowledge batch, whose flat item list has no
   * per-field slot to carry column terms separately.
   */
  static Set<String> collectGlossaryFqns(EntityInterface<?> entity) {
    Set<String> fqns = collectAssetGlossaryFqns(entity);
    if (entity instanceof Table table) {
      collectColumnGlossary(table.getColumns(), fqns);
    }
    return fqns;
  }

  private static void collectColumnGlossary(List<Column> columns, Set<String> into) {
    for (Column column : listOrEmpty(columns)) {
      addGlossaryFqns(column.getTags(), into);
      collectColumnGlossary(column.getChildren(), into);
    }
  }

  static List<String> extractClassificationTags(EntityInterface<?> entity) {
    List<String> tags = new ArrayList<>();
    for (TagLabel tag : listOrEmpty(entity.getTags())) {
      if (tag.getSource() != TagLabel.TagSource.GLOSSARY) {
        tags.add(tag.getTagFQN());
      }
    }
    return tags;
  }

  private static void addGlossaryFqns(List<TagLabel> tags, Set<String> into) {
    for (TagLabel tag : listOrEmpty(tags)) {
      if (tag.getSource() == TagLabel.TagSource.GLOSSARY) {
        into.add(tag.getTagFQN());
      }
    }
  }

  /**
   * Per-item PBAC: when the caller's security context is present (the MCP path), knowledge items
   * the caller cannot view are dropped from the bundle — being allowed to view the asset does not
   * imply access to every glossary term, article, pill, or metric attached to it. Server-internal
   * callers (no security context) are not filtered.
   */
  private boolean canViewKnowledge(String knowledgeType, String knowledgeFqn) {
    return canViewKnowledge(
        authorizer, securityContext, knowledgeType, knowledgeFqn, MetadataOperation.VIEW_BASIC);
  }

  private boolean canViewKnowledge(
      String knowledgeType, String knowledgeFqn, MetadataOperation operation) {
    return canViewKnowledge(authorizer, securityContext, knowledgeType, knowledgeFqn, operation);
  }

  /**
   * Per-item PBAC, parameterized by the operation the datum requires: glossary/metric/page
   * knowledge needs VIEW_BASIC, while a table's test-suite summary is a VIEW_TESTS-protected field
   * (TableResource maps {@code testSuite} to VIEW_TESTS), so upstream data-quality stamping checks
   * that operation instead. Server-internal callers (authorizer == null, e.g. persona
   * materialization) are not filtered here — the same fail-open convention as the other per-item
   * checks in this builder. {@link #upstreamDataQuality()} is the deliberate exception: it is a
   * caller-relative signal, so it is suppressed rather than computed without a caller.
   */
  static boolean canViewKnowledge(
      Authorizer authorizer,
      SecurityContext securityContext,
      String knowledgeType,
      String knowledgeFqn,
      MetadataOperation operation) {
    boolean visible = true;
    if (authorizer != null && securityContext != null) {
      try {
        authorizer.authorize(
            securityContext,
            new OperationContext(knowledgeType, operation),
            new ResourceContext<>(knowledgeType, null, knowledgeFqn));
      } catch (AuthorizationException e) {
        LOG.debug(
            "AIContext: dropping {} {} not viewable by caller: {}",
            knowledgeType,
            knowledgeFqn,
            e.getMessage());
        visible = false;
      } catch (Exception e) {
        // Not an authorization decision (policy-store hiccup, resolution error). Still fail
        // closed, but at WARN so an incomplete context is distinguishable from a denial.
        LOG.warn(
            "AIContext: failed to check access to {} {}; dropping (fail-closed): {}",
            knowledgeType,
            knowledgeFqn,
            e.getMessage());
        visible = false;
      }
    }
    return visible;
  }

  private KnowledgeItem toGlossaryKnowledgeItem(String termFqn) {
    GlossaryTerm term = loadVisibleGlossaryTerm(termFqn);
    return term == null ? null : glossaryKnowledgeItem(term);
  }

  /** Approved terms the caller may view; null for any other term or a failed lookup. */
  private GlossaryTerm loadVisibleGlossaryTerm(String termFqn) {
    GlossaryTerm visible = null;
    try {
      GlossaryTerm term =
          Entity.getEntityByName(Entity.GLOSSARY_TERM, termFqn, "", Include.NON_DELETED);
      if (isGovernedDefinition(term) && canViewKnowledge(Entity.GLOSSARY_TERM, termFqn)) {
        visible = term;
      }
    } catch (Exception e) {
      LOG.warn("AIContext: failed to resolve glossary term {}: {}", termFqn, e.getMessage());
    }
    return visible;
  }

  private static KnowledgeItem glossaryKnowledgeItem(GlossaryTerm term) {
    return new KnowledgeItem()
        .withId(term.getId())
        .withType(KnowledgeItem.Type.GLOSSARY_TERM)
        .withName(term.getName())
        .withDisplayName(term.getDisplayName())
        .withFullyQualifiedName(term.getFullyQualifiedName())
        .withContent(PromptText.forContentRead(term.getDescription()));
  }

  /**
   * A glossary term or metric governs only once Approved; anything else is not a definition the
   * AI may treat as governed. Other entities and a missing status pass
   * (ADR:2026-11-03-only-approved-definitions-reach-ai-context-as-governed-knowledge).
   */
  static boolean isGovernedDefinition(EntityInterface<?> entity) {
    EntityStatus status =
        switch (entity) {
          case GlossaryTerm term -> term.getEntityStatus();
          case Metric metric -> metric.getEntityStatus();
          default -> null;
        };
    return status == null || status == EntityStatus.APPROVED;
  }

  /** A metric attached to or related to the anchor reaches its context only once Approved. */
  static KnowledgeItem metricKnowledgeItem(Metric metric, boolean visible) {
    return visible && isGovernedDefinition(metric)
        ? new KnowledgeItem()
            .withId(metric.getId())
            .withType(KnowledgeItem.Type.METRIC)
            .withName(metric.getName())
            .withDisplayName(metric.getDisplayName())
            .withFullyQualifiedName(metric.getFullyQualifiedName())
            .withContent(metricContent(metric))
        : null;
  }

  /** Concept context, and a metric's definition built from it, present a governed definition. */
  static boolean hasConceptContext(EntityInterface<?> entity) {
    return (entity instanceof GlossaryTerm || entity instanceof Metric)
        && isGovernedDefinition(entity);
  }

  private List<KnowledgeItem> resolveArticles(EntityInterface<?> entity) {
    List<KnowledgeItem> items = new ArrayList<>();
    addItems(
        items,
        capWithLog(findAttachedPages(entity), MAX_ARTICLES, "articles"),
        this::toArticleKnowledgeItem);
    final List<ContextMemory> attached =
        withLinkedDocumentPills(
            loadPills(findAttachedPills(entity)),
            findLinkedDocuments(entity),
            this::openableByCaller,
            this::extractedPills);
    pillsForContext(attached, this::visibleToCaller)
        .forEach(pill -> items.add(toPillKnowledgeItem(pill)));
    return items;
  }

  /**
   * Adds, after the asset's own pills, the pills extracted from the documents linked to it that the
   * caller may open; never a document's text. They share the asset's pill cap and knowledge budget
   * (ADR:2026-12-08-linked-documents-reach-ai-context-as-their-approved-memories).
   */
  static List<ContextMemory> withLinkedDocumentPills(
      final List<ContextMemory> attached,
      final List<ContextFile> linkedDocuments,
      final UnaryOperator<List<ContextFile>> openableByCaller,
      final Function<List<UUID>, List<ContextMemory>> extractedPills) {
    final List<ContextFile> live =
        linkedDocuments.stream().filter(file -> !Boolean.TRUE.equals(file.getDeleted())).toList();
    final List<UUID> documentIds =
        openableByCaller.apply(live).stream().map(ContextFile::getId).toList();
    final Map<UUID, ContextMemory> pills = new LinkedHashMap<>();
    attached.forEach(pill -> pills.putIfAbsent(pill.getId(), pill));
    if (!documentIds.isEmpty()) {
      extractedPills.apply(documentIds).forEach(pill -> pills.putIfAbsent(pill.getId(), pill));
    }
    return new ArrayList<>(pills.values());
  }

  /**
   * Documents linked to the asset ({@code asset --RELATED_TO--> contextFile}), read without their
   * extracted text. Which documents a caller may open depends on who asks, so a build with no
   * caller (persona materialization, whose shared documents drop pills anyway) reads none.
   */
  private List<ContextFile> findLinkedDocuments(final EntityInterface<?> entity) {
    List<ContextFile> documents = List.of();
    if (authorizer != null && securityContext != null) {
      try {
        final List<UUID> ids =
            Entity.getEntityRepository(entityType)
                .findToRecords(
                    entity.getId(), entityType, Relationship.RELATED_TO, Entity.CONTEXT_FILE)
                .stream()
                .map(EntityRelationshipRecord::getId)
                .distinct()
                .toList();
        documents = ids.isEmpty() ? List.of() : loadDocuments(ids);
      } catch (Exception e) {
        LOG.warn("AIContext: failed to list linked documents for {}: {}", fqn, e.getMessage());
      }
    }
    return documents;
  }

  private List<ContextFile> loadDocuments(final List<UUID> ids) {
    final ContextFileRepository files = contextFileRepository();
    return files.getWithoutExtractedText(
        capWithLog(ids, MAX_PILLS_SCANNED, "linked documents"),
        ResourceContext.authorizationFields(
            files, files.getFields(ContextFileVisibility.guardFields(null))),
        Include.NON_DELETED);
  }

  /** The rule the Documents listing applies: the caller's row check, then the file's sharing. */
  private List<ContextFile> openableByCaller(final List<ContextFile> documents) {
    List<ContextFile> openable = List.of();
    try {
      openable =
          documents.isEmpty()
              ? documents
              : contextFileRepository()
                  .retainVisible(
                      documents,
                      securityContext,
                      new ViewPermissionFilter(authorizer),
                      List.of(MetadataOperation.VIEW_BASIC));
    } catch (Exception e) {
      // Fail closed: a document whose access could not be decided is left out.
      LOG.warn("AIContext: failed to check linked documents for {}: {}", fqn, e.getMessage());
    }
    return openable;
  }

  /** The pills extracted from the documents, newest first, since the pill cap keeps the first ones. */
  private List<ContextMemory> extractedPills(final List<UUID> documentIds) {
    // The bulk read by id does not keep the query's order.
    return loadPills(findExtractedPills(documentIds)).stream()
        .sorted(Comparator.comparing(ContextMemory::getUpdatedAt).reversed())
        .toList();
  }

  /**
   * Approved, live pills extracted from the documents ({@code contextFile --MENTIONED_IN-->
   * contextMemory}). The query filters the status, so unapproved candidates cannot fill the scan
   * window.
   */
  private List<EntityReference> findExtractedPills(final List<UUID> documentIds) {
    List<EntityReference> pills = new ArrayList<>();
    try {
      pills =
          Entity.getCollectionDAO()
              .contextMemoryDAO()
              .listExtractedFromFiles(
                  documentIds.stream().map(UUID::toString).toList(),
                  Relationship.MENTIONED_IN.ordinal(),
                  ContextMemoryStatus.APPROVED.value(),
                  MAX_PILLS_SCANNED)
              .stream()
              .map(
                  id ->
                      new EntityReference()
                          .withId(UUID.fromString(id))
                          .withType(Entity.CONTEXT_MEMORY))
              .toList();
    } catch (Exception e) {
      LOG.warn("AIContext: failed to list document pills for {}: {}", fqn, e.getMessage());
    }
    return pills;
  }

  private static ContextFileRepository contextFileRepository() {
    return (ContextFileRepository) Entity.getEntityRepository(Entity.CONTEXT_FILE);
  }

  /**
   * Retired and hidden pills stay attached to their asset, so they are dropped before the cap
   * rather than using up the slots of pills that would reach the context.
   */
  static List<ContextMemory> pillsForContext(
      List<ContextMemory> attached, UnaryOperator<List<ContextMemory>> visibleToCaller) {
    List<ContextMemory> approved =
        attached.stream().filter(AIContextBuilder::isActivePill).toList();
    return capList(visibleToCaller.apply(approved), MAX_ARTICLES);
  }

  private List<ContextMemory> loadPills(List<EntityReference> refs) {
    List<ContextMemory> pills = new ArrayList<>();
    try {
      pills =
          Entity.getEntities(
              capWithLog(refs, MAX_PILLS_SCANNED, "attached pills"),
              ContextMemoryVisibility.guardFields(Entity.CONTEXT_MEMORY, ""),
              Include.NON_DELETED);
    } catch (Exception e) {
      LOG.warn("AIContext: failed to fetch knowledge pills for {}: {}", fqn, e.getMessage());
    }
    return pills;
  }

  private List<ContextMemory> visibleToCaller(List<ContextMemory> pills) {
    return securityContext == null
        ? pills
        : ContextMemoryVisibility.filterByVisibility(pills, securityContext);
  }

  private void addItems(
      List<KnowledgeItem> items,
      List<EntityReference> refs,
      Function<EntityReference, KnowledgeItem> mapper) {
    for (EntityReference ref : refs) {
      KnowledgeItem item = mapper.apply(ref);
      if (item != null) {
        items.add(item);
      }
    }
  }

  private List<EntityReference> findAttachedPills(EntityInterface<?> entity) {
    // Edge direction: primaryEntity --APPLIED_TO--> contextMemory (see ContextMemoryRepository).
    // The asset is the FROM side, so the pills are resolved as the TO side via findTo.
    List<EntityReference> pills = new ArrayList<>();
    try {
      pills =
          Entity.getEntityRepository(entityType)
              .findTo(entity.getId(), entityType, Relationship.APPLIED_TO, Entity.CONTEXT_MEMORY);
    } catch (Exception e) {
      LOG.warn("AIContext: failed to list knowledge pills for {}: {}", fqn, e.getMessage());
    }
    return pills;
  }

  private KnowledgeItem toPillKnowledgeItem(ContextMemory pill) {
    KnowledgeItem item =
        new KnowledgeItem()
            .withId(pill.getId())
            .withType(KnowledgeItem.Type.CONTEXT_MEMORY)
            .withName(pill.getName())
            .withDisplayName(pill.getDisplayName())
            .withFullyQualifiedName(pill.getFullyQualifiedName())
            .withContent(pillContent(pill));
    stampStaleness(
        item, pill.getUpdatedAt(), assetUpdatedAt, assetDataQuality, upstreamDataQuality());
    return item;
  }

  /**
   * Mirrors the glossary path's approval gating: only Approved memories are settled knowledge that
   * may reach agents as current context (issue #32260).
   */
  static boolean isActivePill(ContextMemory pill) {
    return pill.getEntityStatus() == ContextMemoryStatus.APPROVED;
  }

  private static String pillContent(ContextMemory pill) {
    String content = pill.getDescription();
    if (!nullOrEmpty(pill.getSummary())) {
      content = pill.getSummary();
    } else if (!nullOrEmpty(pill.getAnswer())) {
      content = pill.getAnswer();
    }
    return PromptText.forContentRead(content);
  }

  record ResolvedMetrics(List<KnowledgeItem> items, boolean omittedVisibleRelation) {}

  private ResolvedMetrics resolveMetrics(final EntityInterface<?> entity) {
    final List<EntityReference> related =
        entity instanceof Metric metric ? listOrEmpty(metric.getRelatedMetrics()) : List.of();
    final List<EntityReference> references = new ArrayList<>(findAttachedMetrics(entity));
    references.addAll(related);
    return resolveBoundedMetrics(
        references,
        includeMetricSemantics ? related : List.of(),
        this::toMetricKnowledgeItem,
        this::containsEligibleRelatedMetric);
  }

  static ResolvedMetrics resolveBoundedMetrics(
      final List<EntityReference> references,
      final List<EntityReference> related,
      final Function<EntityReference, KnowledgeItem> mapper,
      final Predicate<List<EntityReference>> containsEligibleMetric) {
    final List<EntityReference> candidates =
        references.stream().distinct().limit(MAX_KNOWLEDGE_ITEMS).toList();
    final List<KnowledgeItem> items =
        candidates.stream().map(mapper).filter(Objects::nonNull).toList();
    final boolean omittedVisibleRelation =
        !related.isEmpty()
            && candidates.size() == MAX_KNOWLEDGE_ITEMS
            && hasVisibleOmittedRelation(candidates, related, containsEligibleMetric);
    return new ResolvedMetrics(items, omittedVisibleRelation);
  }

  private static boolean hasVisibleOmittedRelation(
      final List<EntityReference> candidates,
      final List<EntityReference> related,
      final Predicate<List<EntityReference>> containsEligibleMetric) {
    final Set<String> inspected =
        candidates.stream().map(EntityReference::getFullyQualifiedName).collect(Collectors.toSet());
    final Iterator<EntityReference> omitted =
        related.stream()
            .filter(ref -> ref.getFullyQualifiedName() != null)
            .filter(ref -> !inspected.contains(ref.getFullyQualifiedName()))
            .iterator();
    final Iterator<List<EntityReference>> batches =
        Iterators.limit(
            Iterators.partition(omitted, MAX_KNOWLEDGE_ITEMS),
            MAX_RELATED_METRIC_LOOKAHEAD_BATCHES);
    boolean eligible = false;
    while (!eligible && batches.hasNext()) {
      eligible = containsEligibleMetric.test(batches.next());
    }
    return eligible;
  }

  private boolean containsEligibleRelatedMetric(final List<EntityReference> references) {
    boolean eligible = false;
    try {
      final MetricRepository repository =
          (MetricRepository) Entity.getEntityRepository(Entity.METRIC);
      final List<UUID> ids =
          references.stream()
              .map(EntityReference::getId)
              .filter(Objects::nonNull)
              .distinct()
              .toList();
      final List<Metric> approved =
          repository
              .get(null, ids, ResourceContext.authorizationFields(repository), Include.NON_DELETED)
              .stream()
              .filter(AIContextBuilder::isGovernedDefinition)
              .toList();
      final List<Metric> permitted =
          authorizer == null || securityContext == null
              ? approved
              : new ViewPermissionFilter(authorizer)
                  .retainPermitted(
                      securityContext,
                      Entity.METRIC,
                      repository,
                      approved,
                      List.of(MetadataOperation.VIEW_BASIC));
      eligible = !permitted.isEmpty();
    } catch (RuntimeException e) {
      LOG.warn(
          "AIContext: failed to check omitted related metrics for {}: {}", fqn, e.getMessage());
    }
    return eligible;
  }

  private List<EntityReference> findAttachedMetrics(EntityInterface<?> entity) {
    List<EntityReference> metrics = new ArrayList<>();
    try {
      metrics =
          Entity.getEntityRepository(entityType)
              .findFrom(entity.getId(), entityType, Relationship.APPLIED_TO, Entity.METRIC);
    } catch (Exception e) {
      LOG.warn("AIContext: failed to list metrics for {}: {}", fqn, e.getMessage());
    }
    return metrics;
  }

  private KnowledgeItem toMetricKnowledgeItem(EntityReference ref) {
    KnowledgeItem item = null;
    try {
      Metric metric = Entity.getEntity(ref, "", Include.NON_DELETED);
      item =
          metricKnowledgeItem(
              metric, canViewKnowledge(Entity.METRIC, metric.getFullyQualifiedName()));
    } catch (Exception e) {
      LOG.warn("AIContext: failed to fetch metric {}: {}", ref.getName(), e.getMessage());
    }
    return item;
  }

  /**
   * The full (un-budgeted) body of a knowledge entity, keeping the per-type extraction (metric
   * expression, pill answer) in one place so it matches what the bundle excerpts.
   */
  public static String fullContentOf(EntityInterface<?> entity) {
    String content;
    if (entity instanceof Metric metric) {
      content = metricContent(metric);
    } else if (entity instanceof ContextMemory pill) {
      content = pillContent(pill);
    } else {
      content = PromptText.forContentRead(entity.getDescription());
    }
    return content;
  }

  /**
   * Block-editor rich text is persisted HTML-entity-escaped (e.g. {@code &#96;} for a backtick,
   * {@code &gt;&#61;} for {@code >=}). Un-escape it before it enters the AIContext so the markdown an
   * LLM consumes carries real code fences and operators, not their entity references.
   */
  static String unescapeRichText(String value) {
    return nullOrEmpty(value) ? value : StringEscapeUtils.unescapeHtml4(value);
  }

  static String metricContent(Metric metric) {
    StringBuilder content = new StringBuilder();
    String description = PromptText.forContentRead(metric.getDescription());
    if (!nullOrEmpty(description) && !description.isBlank()) {
      content.append(description);
    }
    MetricExpression expression = metric.getMetricExpression();
    if (expression != null && !nullOrEmpty(expression.getCode())) {
      if (content.length() > 0) {
        content.append('\n');
      }
      content.append(expression.getCode());
    }
    return content.toString();
  }

  private List<EntityReference> findAttachedPages(EntityInterface<?> entity) {
    List<EntityReference> pages = new ArrayList<>();
    try {
      pages =
          Entity.getEntityRepository(entityType)
              .findTo(entity.getId(), entityType, Relationship.HAS, Entity.PAGE);
    } catch (Exception e) {
      LOG.warn("AIContext: failed to list attached articles for {}: {}", fqn, e.getMessage());
    }
    return pages;
  }

  private KnowledgeItem toArticleKnowledgeItem(EntityReference ref) {
    KnowledgeItem item = null;
    try {
      Page page = Entity.getEntity(ref, "", Include.NON_DELETED);
      if (page.getPageType() != PageType.FOLDER
          && canViewKnowledge(Entity.PAGE, page.getFullyQualifiedName())) {
        item =
            new KnowledgeItem()
                .withId(page.getId())
                .withType(KnowledgeItem.Type.PAGE)
                .withName(page.getName())
                .withDisplayName(page.getDisplayName())
                .withFullyQualifiedName(page.getFullyQualifiedName())
                .withContent(
                    page.getPageType() == PageType.QUICK_LINK
                        ? PromptText.forContentRead(page.getDescription())
                        : PromptText.forBudgetedArticleRead(
                            new ArticleMarkdownService(new ViewPermissionFilter(authorizer))
                                .forAgents(securityContext, page.getDescription())));
      }
    } catch (Exception e) {
      LOG.warn(
          "AIContext: failed to fetch article {}: {}", ref.getFullyQualifiedName(), e.getMessage());
    }
    return item;
  }

  private AssetContext buildAssetContext(
      final EntityInterface<?> entity,
      final ResolvedMetrics metrics,
      final List<KnowledgeItem> articles) {
    AssetContext context = new AssetContext();
    if (entity instanceof Table table) {
      TableContext tableContext = buildTableContext(table).withSampleData(resolveSampleData(table));
      resolveColumnGlossary(tableContext.getColumns(), this::loadVisibleGlossaryTerm);
      context.withTable(tableContext);
    }
    if (hasConceptContext(entity)) {
      ConceptContext concept =
          new ConceptContextBuilder(
                  new ConceptContextCatalog(
                      authorizer,
                      securityContext,
                      table -> resolveObservability(table, null),
                      this::resolveSampleData))
              .build(entity, metrics.items(), articles);
      context.withConceptContext(concept);
      if (entity instanceof Metric metric) {
        context.withGeneric(
            buildMetricContext(
                metric, concept, includeMetricSemantics, metrics.omittedVisibleRelation()));
      }
    }
    return context;
  }

  /**
   * Wide tables repeat the same term across many columns, so each distinct term is loaded and
   * authorized once. Every column still gets its own item because the knowledge budget trims items
   * in place.
   */
  static void resolveColumnGlossary(
      List<FieldContext> fields, Function<String, GlossaryTerm> loadVisibleTerm) {
    Map<String, GlossaryTerm> visibleTerms = new HashMap<>();
    fields.stream()
        .flatMap(field -> listOrEmpty(field.getGlossaryTerms()).stream())
        .map(KnowledgeItem::getFullyQualifiedName)
        .distinct()
        .forEach(termFqn -> visibleTerms.put(termFqn, loadVisibleTerm.apply(termFqn)));
    fields.forEach(
        field ->
            field.withGlossaryTerms(
                listOrEmpty(field.getGlossaryTerms()).stream()
                    .map(reference -> visibleTerms.get(reference.getFullyQualifiedName()))
                    .filter(Objects::nonNull)
                    .map(AIContextBuilder::glossaryKnowledgeItem)
                    .toList()));
  }

  private TableData resolveSampleData(Table table) {
    if (authorizer == null || securityContext == null) {
      return null;
    }
    TableRepository repository = (TableRepository) Entity.getEntityRepository(Entity.TABLE);
    // Resolved by id rather than wrapping the already-loaded table: the pre-resolved constructor
    // never runs resolveEntity(), so owners and domains would be absent (TABLE_FIELDS does not ask
    // for them) and every owner- or domain-conditioned rule would misfire — including the PII
    // decision below, which would mask an owner's own sample data.
    ResourceContext<Table> resourceContext =
        new ResourceContext<>(Entity.TABLE, table.getId(), null);
    try {
      authorizer.authorize(
          securityContext,
          new OperationContext(Entity.TABLE, MetadataOperation.VIEW_SAMPLE_DATA),
          resourceContext);
      boolean canViewPii = authorizer.authorizePII(securityContext, resourceContext.getOwners());
      return boundedSampleData(repository.getSampleData(table.getId(), canViewPii).getSampleData());
    } catch (AuthorizationException e) {
      LOG.debug("AIContext: sample data omitted for {}: permission denied", fqn);
    } catch (RuntimeException e) {
      LOG.warn("AIContext: failed to load sample data for {}: {}", fqn, e.getMessage());
    }
    return null;
  }

  static TableData boundedSampleData(TableData sampleData) {
    if (sampleData == null) {
      return null;
    }
    List<String> columns =
        sampleData.getColumns() == null ? null : new ArrayList<>(sampleData.getColumns());
    List<List<Object>> rows =
        listOrEmpty(sampleData.getRows()).stream()
            .limit(MAX_SAMPLE_ROWS)
            .<List<Object>>map(row -> row == null ? null : new ArrayList<>(row))
            .toList();
    return new TableData().withColumns(columns).withRows(rows);
  }

  static GenericAssetContext buildMetricContext(
      final Metric metric,
      final ConceptContext concept,
      final boolean includeSemantics,
      final boolean omittedVisibleRelation) {
    final MetricExpression expression = metric.getMetricExpression();
    final GenericAssetContext context =
        new GenericAssetContext()
            .withDefinition(expression == null ? null : expression.getCode())
            .withSourceAssets(
                listOrEmpty(concept.getBindings()).stream()
                    .filter(binding -> Entity.TABLE.equals(binding.getAssetType()))
                    .map(binding -> binding.getAssetFqn())
                    .distinct()
                    .toList());
    if (includeSemantics) {
      addMetricProjection(metric, concept, context, omittedVisibleRelation);
    } else {
      context.withDimensions(null).withMeasures(null).withFilters(null).withRelatedMetrics(null);
    }
    return context;
  }

  private static void addMetricProjection(
      final Metric metric,
      final ConceptContext concept,
      final GenericAssetContext context,
      final boolean omittedVisibleRelation) {
    final List<String> related = relatedMetricFqns(metric, concept);
    context
        .withDimensions(nullOrEmpty(metric.getDimensions()) ? null : metric.getDimensions())
        .withMeasures(nullOrEmpty(metric.getMeasures()) ? null : metric.getMeasures())
        .withFilters(nullOrEmpty(concept.getFilters()) ? null : concept.getFilters())
        .withRelatedMetrics(related)
        .withSemanticFieldsTruncated(omittedVisibleRelation ? Boolean.TRUE : null);
  }

  private static List<String> relatedMetricFqns(final Metric metric, final ConceptContext concept) {
    final Set<String> visible =
        listOrEmpty(concept.getMetrics()).stream()
            .map(KnowledgeItem::getFullyQualifiedName)
            .filter(Objects::nonNull)
            .collect(Collectors.toSet());
    final List<String> related =
        listOrEmpty(metric.getRelatedMetrics()).stream()
            .map(EntityReference::getFullyQualifiedName)
            .filter(Objects::nonNull)
            .filter(visible::contains)
            .distinct()
            .toList();
    return related.isEmpty() ? null : related;
  }

  /**
   * Materializes the cheap, entity-local structural context onto an entity's search document: a
   * normalized {@code aiContext} blob (served with the entity) plus a queryable
   * {@code aiContextForeignKeyTargets} keyword list of the columns this table's foreign keys
   * reference. Only tables carry structural context today; other entity types are a no-op.
   */
  public static void applySearchFields(Map<String, Object> doc, EntityInterface<?> entity) {
    if (entity instanceof Table table) {
      TableContext context = buildTableContext(table);
      doc.put("aiContext", Map.of("table", JsonUtils.getMap(context)));
      List<String> foreignKeyTargets = foreignKeyTargets(context);
      if (!foreignKeyTargets.isEmpty()) {
        doc.put("aiContextForeignKeyTargets", foreignKeyTargets);
      }
    }
  }

  static List<String> foreignKeyTargets(TableContext context) {
    List<String> targets = new ArrayList<>();
    for (ForeignKey foreignKey : listOrEmpty(context.getForeignKeys())) {
      targets.addAll(listOrEmpty(foreignKey.getReferredColumns()));
    }
    return targets;
  }

  static TableContext buildTableContext(Table table) {
    return new TableContext()
        .withColumns(toFieldContexts(table.getColumns()))
        .withPrimaryKey(extractPrimaryKey(table))
        .withForeignKeys(extractForeignKeys(table))
        .withFrequentJoins(extractJoins(table))
        .withPartitionColumns(extractPartitionColumns(table))
        .withSchemaDefinition(table.getSchemaDefinition())
        .withDataModel(toDataModelContext(table.getDataModel()));
  }

  /**
   * Projects the table's dbt/DDL {@link DataModel} into the AI context: its type, model-file path,
   * source project, and the SQL that defines it — the compiled SQL when present, else the raw
   * (templated) SQL. Returns null when the table carries no model, so the section is skipped.
   */
  static TableDataModel toDataModelContext(DataModel dataModel) {
    TableDataModel context = null;
    if (dataModel != null) {
      context =
          new TableDataModel()
              .withModelType(modelTypeValue(dataModel))
              .withPath(dataModel.getPath())
              .withSourceProject(dataModel.getDbtSourceProject())
              .withSql(boundedSql(definingSql(dataModel)));
      if (isEmptyDataModel(context)) {
        context = null;
      }
    }
    return context;
  }

  private static String definingSql(DataModel dataModel) {
    return nullOrEmpty(dataModel.getSql()) ? dataModel.getRawSql() : dataModel.getSql();
  }

  private static String modelTypeValue(DataModel dataModel) {
    return dataModel.getModelType() == null ? null : dataModel.getModelType().value();
  }

  private static String boundedSql(String sql) {
    String result = sql;
    if (!nullOrEmpty(sql) && sql.length() > MAX_DATA_MODEL_SQL_CHARS) {
      result = sql.substring(0, MAX_DATA_MODEL_SQL_CHARS) + "\n… (truncated)";
    }
    return result;
  }

  private static boolean isEmptyDataModel(TableDataModel model) {
    return nullOrEmpty(model.getModelType())
        && nullOrEmpty(model.getPath())
        && nullOrEmpty(model.getSourceProject())
        && nullOrEmpty(model.getSql());
  }

  static List<FieldContext> toFieldContexts(List<Column> columns) {
    return toFieldContexts(columns, "");
  }

  private static List<FieldContext> toFieldContexts(List<Column> columns, String parentName) {
    List<FieldContext> fields = new ArrayList<>();
    for (Column column : listOrEmpty(columns)) {
      String name = parentName.isEmpty() ? column.getName() : parentName + "." + column.getName();
      Set<String> terms = new LinkedHashSet<>();
      addGlossaryFqns(column.getTags(), terms);
      fields.add(
          new FieldContext()
              .withName(name)
              .withDataType(columnType(column))
              .withDataTypeEnum(column.getDataType() == null ? null : column.getDataType().value())
              .withConstraint(
                  column.getConstraint() == null ? null : column.getConstraint().value())
              .withDescription(unescapeRichText(column.getDescription()))
              .withGlossaryTerms(
                  capped(terms, MAX_KNOWLEDGE_ITEMS).stream()
                      .map(
                          term ->
                              new KnowledgeItem()
                                  .withType(KnowledgeItem.Type.GLOSSARY_TERM)
                                  .withFullyQualifiedName(term))
                      .toList()));
      fields.addAll(toFieldContexts(column.getChildren(), name));
    }
    return fields;
  }

  static String columnType(Column column) {
    String display = column.getDataTypeDisplay();
    return !nullOrEmpty(display)
        ? display
        : (column.getDataType() == null ? null : column.getDataType().value());
  }

  static List<String> extractPrimaryKey(Table table) {
    List<String> primaryKey = new ArrayList<>();
    for (TableConstraint constraint : listOrEmpty(table.getTableConstraints())) {
      if (constraint.getConstraintType() == TableConstraint.ConstraintType.PRIMARY_KEY) {
        primaryKey.addAll(listOrEmpty(constraint.getColumns()));
      }
    }
    for (Column column : listOrEmpty(table.getColumns())) {
      if (column.getConstraint() == org.openmetadata.schema.type.ColumnConstraint.PRIMARY_KEY
          && !primaryKey.contains(column.getName())) {
        primaryKey.add(column.getName());
      }
    }
    return primaryKey;
  }

  static List<ForeignKey> extractForeignKeys(Table table) {
    List<ForeignKey> foreignKeys = new ArrayList<>();
    for (TableConstraint constraint : listOrEmpty(table.getTableConstraints())) {
      if (constraint.getConstraintType() == TableConstraint.ConstraintType.FOREIGN_KEY) {
        foreignKeys.add(
            new ForeignKey()
                .withColumns(constraint.getColumns())
                .withReferredColumns(constraint.getReferredColumns())
                .withRelationshipType(cardinality(constraint)));
      }
    }
    return foreignKeys;
  }

  private static String cardinality(TableConstraint constraint) {
    return constraint.getRelationshipType() == null
        ? null
        : constraint.getRelationshipType().value();
  }

  static List<JoinHint> extractJoins(Table table) {
    List<JoinHint> hints = new ArrayList<>();
    TableJoins joins = table.getJoins();
    if (joins != null) {
      for (ColumnJoin columnJoin : listOrEmpty(joins.getColumnJoins())) {
        collectJoinHints(columnJoin, hints);
      }
    }
    hints.sort(Comparator.comparingInt(AIContextBuilder::joinCount).reversed());
    return capList(hints, MAX_JOIN_HINTS);
  }

  private static void collectJoinHints(ColumnJoin columnJoin, List<JoinHint> hints) {
    for (JoinedWith joinedWith : listOrEmpty(columnJoin.getJoinedWith())) {
      hints.add(
          new JoinHint()
              .withColumn(columnJoin.getColumnName())
              .withJoinedWith(joinedWith.getFullyQualifiedName())
              .withJoinCount(joinedWith.getJoinCount()));
    }
  }

  private static int joinCount(JoinHint hint) {
    return hint.getJoinCount() == null ? 0 : hint.getJoinCount();
  }

  static List<String> extractPartitionColumns(Table table) {
    List<String> columns = new ArrayList<>();
    TablePartition partition = table.getTablePartition();
    if (partition != null) {
      for (PartitionColumnDetails details : listOrEmpty(partition.getColumns())) {
        columns.add(details.getColumnName());
      }
    }
    return columns;
  }

  private static <T> List<T> capped(Set<T> values, int max) {
    return capList(new ArrayList<>(values), max);
  }

  private static <T> List<T> capList(List<T> values, int max) {
    return values.size() > max ? new ArrayList<>(values.subList(0, max)) : values;
  }

  /**
   * Caps to {@code max} and surfaces any overflow: the kept subset is currently unranked, so a
   * dropped item could be more relevant than a kept one. Logging keeps the truncation from being
   * silent until relevance/recency ranking is added.
   */
  private <T> List<T> capWithLog(List<T> values, int max, String label) {
    if (values.size() > max) {
      LOG.debug(
          "AIContext {}: dropped {} of {} {} at the cap of {} (unranked overflow)",
          fqn,
          values.size() - max,
          values.size(),
          label,
          max);
    }
    return capList(values, max);
  }
}
