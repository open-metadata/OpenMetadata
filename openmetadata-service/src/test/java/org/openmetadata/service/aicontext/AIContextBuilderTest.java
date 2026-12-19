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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.core.SecurityContext;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.MockedStatic;
import org.openmetadata.schema.api.data.MetricDimension;
import org.openmetadata.schema.api.data.MetricExpression;
import org.openmetadata.schema.api.data.MetricMeasure;
import org.openmetadata.schema.api.services.CreateDatabaseService;
import org.openmetadata.schema.entity.context.ContextMemory;
import org.openmetadata.schema.entity.context.ContextMemoryStatus;
import org.openmetadata.schema.entity.context.MemoryShareConfig;
import org.openmetadata.schema.entity.context.MemoryVisibility;
import org.openmetadata.schema.entity.data.ContextFile;
import org.openmetadata.schema.entity.data.GlossaryTerm;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.entity.data.Page;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.tests.type.TestSummary;
import org.openmetadata.schema.type.AIContext;
import org.openmetadata.schema.type.CardinalityDistribution;
import org.openmetadata.schema.type.Column;
import org.openmetadata.schema.type.ColumnConstraint;
import org.openmetadata.schema.type.ColumnDataType;
import org.openmetadata.schema.type.ColumnJoin;
import org.openmetadata.schema.type.ColumnLineage;
import org.openmetadata.schema.type.ColumnProfile;
import org.openmetadata.schema.type.DataModel;
import org.openmetadata.schema.type.Edge;
import org.openmetadata.schema.type.EntityLineage;
import org.openmetadata.schema.type.EntityReference;
import org.openmetadata.schema.type.Include;
import org.openmetadata.schema.type.JoinedWith;
import org.openmetadata.schema.type.LineageDetails;
import org.openmetadata.schema.type.MetadataOperation;
import org.openmetadata.schema.type.PartitionColumnDetails;
import org.openmetadata.schema.type.TableConstraint;
import org.openmetadata.schema.type.TableData;
import org.openmetadata.schema.type.TableJoins;
import org.openmetadata.schema.type.TablePartition;
import org.openmetadata.schema.type.TableProfile;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.aicontext.AssetContext;
import org.openmetadata.schema.type.aicontext.ColumnProfileSummary;
import org.openmetadata.schema.type.aicontext.ConceptBinding;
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
import org.openmetadata.service.resources.drive.ContextFileVisibility;
import org.openmetadata.service.search.SearchRepository;
import org.openmetadata.service.search.vector.PageBodyTextContributor;
import org.openmetadata.service.search.vector.VectorDocBuilder;
import org.openmetadata.service.search.vector.VectorIndexService;
import org.openmetadata.service.security.AuthorizationException;
import org.openmetadata.service.security.Authorizer;
import org.openmetadata.service.security.policyevaluator.OperationContext;

/**
 * Unit tests for the pure structural transforms of {@link AIContextBuilder}. These verify that the
 * strong SQL-generation signals — foreign keys, empirical joins, primary key, partitions, and
 * column schema — are extracted from a {@link Table} without touching any repository.
 */
class AIContextBuilderTest {

  private static final String CUSTOMERS_ID_FQN = "svc.db.sch.customers.id";

  @Test
  void metricContextCarriesSemanticFieldsWithoutChangingExpressionOrBindings() {
    final MetricDimension dimension =
        new MetricDimension()
            .withName("region")
            .withFullyQualifiedName("revenue.dimension.region")
            .withType(MetricDimension.Type.CATEGORICAL)
            .withExpression("customer_region");
    final MetricMeasure measure =
        new MetricMeasure().withName("amount").withAggregation("sum").withExpression("amount");
    final Metric metric =
        new Metric()
            .withMetricExpression(new MetricExpression().withCode("SUM(amount)"))
            .withDimensions(List.of(dimension))
            .withMeasures(List.of(measure))
            .withRelatedMetrics(
                List.of(new EntityReference().withFullyQualifiedName("net_revenue")));
    final ConceptContext concept =
        new ConceptContext()
            .withFilters(List.of("status = 'paid'", "amount > 0"))
            .withMetrics(List.of(new KnowledgeItem().withFullyQualifiedName("net_revenue")))
            .withBindings(
                List.of(
                    new ConceptBinding().withAssetType(Entity.TABLE).withAssetFqn("svc.db.orders"),
                    new ConceptBinding().withAssetType(Entity.TABLE).withAssetFqn("svc.db.orders"),
                    new ConceptBinding()
                        .withAssetType(Entity.DASHBOARD)
                        .withAssetFqn("svc.sales")));

    final GenericAssetContext context =
        AIContextBuilder.buildMetricContext(metric, concept, true, false);

    assertEquals("SUM(amount)", context.getDefinition());
    assertEquals(List.of(dimension), context.getDimensions());
    assertEquals(List.of(measure), context.getMeasures());
    assertEquals(List.of("status = 'paid'", "amount > 0"), context.getFilters());
    assertEquals(List.of("net_revenue"), context.getRelatedMetrics());
    assertEquals(List.of("svc.db.orders"), context.getSourceAssets());
  }

  @Test
  void metricContextOmitsUndeclaredAndEmptySemanticFields() {
    for (final Metric metric :
        List.of(
            new Metric(),
            new Metric()
                .withMetricExpression(new MetricExpression())
                .withDimensions(List.of())
                .withMeasures(List.of())
                .withRelatedMetrics(List.of()))) {
      final GenericAssetContext context =
          AIContextBuilder.buildMetricContext(metric, new ConceptContext(), true, false);

      assertNull(context.getDefinition());
      assertNull(context.getDimensions());
      assertNull(context.getMeasures());
      assertNull(context.getFilters());
      assertNull(context.getRelatedMetrics());
      assertTrue(context.getSourceAssets().isEmpty());
    }
    assertNull(
        AIContextBuilder.buildMetricContext(
                new Metric(), new ConceptContext().withFilters(List.of()), true, false)
            .getFilters());
  }

  @Test
  void metricContextRetainsSemanticsWithoutAnExpressionWhenKnowledgeIsBudgeted() {
    final Metric metric =
        new Metric().withDimensions(List.of(new MetricDimension().withName("region")));
    final GenericAssetContext generic =
        AIContextBuilder.buildMetricContext(
            metric, new ConceptContext().withFilters(List.of("status = 'paid'")), true, false);
    final KnowledgeItem attached = knowledgeItem("related", "x".repeat(4000));
    final AIContext context =
        new AIContext()
            .withAssetContext(new AssetContext().withGeneric(generic))
            .withMetrics(List.of(attached));

    new AIContextBuilder(Entity.METRIC, "revenue")
        .withMetricSemantics(true)
        .withKnowledgeBudget(800)
        .applyKnowledgeBudget(context);

    assertNull(generic.getDefinition());
    assertEquals("region", generic.getDimensions().getFirst().getName());
    assertEquals(List.of("status = 'paid'"), generic.getFilters());
    assertTrue(attached.getContentTruncated());
    assertTrue(attached.getContent().length() <= 800);
  }

  @Test
  void metricContextOnlyReferencesVisibleRelatedMetricsAndDeduplicatesFqns() {
    final Metric metric =
        new Metric()
            .withRelatedMetrics(
                List.of(
                    new EntityReference().withFullyQualifiedName("visible"),
                    new EntityReference().withFullyQualifiedName("hidden"),
                    new EntityReference().withFullyQualifiedName("visible"),
                    new EntityReference()));
    final ConceptContext concept =
        new ConceptContext()
            .withMetrics(
                List.of(
                    new KnowledgeItem().withFullyQualifiedName("visible"),
                    new KnowledgeItem().withFullyQualifiedName("attached_only")));

    final GenericAssetContext context =
        AIContextBuilder.buildMetricContext(metric, concept, true, false);

    assertEquals(List.of("visible"), context.getRelatedMetrics());
    assertNull(
        AIContextBuilder.buildMetricContext(metric, new ConceptContext(), true, false)
            .getRelatedMetrics());
  }

  @Test
  void metricSemanticsShareTheKnowledgeBudgetAndKeepCompleteEntries() {
    final List<MetricDimension> dimensions = new ArrayList<>();
    for (int index = 0; index < 60; index++) {
      dimensions.add(
          new MetricDimension()
              .withName("dimension_" + index)
              .withExpression("'\\\"\\n'".repeat(12)));
    }
    final Metric metric = new Metric().withDimensions(dimensions);
    final GenericAssetContext generic =
        AIContextBuilder.buildMetricContext(metric, new ConceptContext(), true, false);
    final KnowledgeItem attached = knowledgeItem("attached", "x".repeat(4000));
    final AIContext context =
        new AIContext()
            .withAssetContext(new AssetContext().withGeneric(generic))
            .withMetrics(List.of(attached));

    new AIContextBuilder(Entity.METRIC, "revenue")
        .withMetricSemantics(true)
        .withKnowledgeBudget(800)
        .applyKnowledgeBudget(context);

    assertTrue(generic.getSemanticFieldsTruncated());
    assertTrue(generic.getDimensions().size() < dimensions.size());
    assertEquals(dimensions.getFirst(), generic.getDimensions().getFirst());
    final int contentChars = attached.getContent() == null ? 0 : attached.getContent().length();
    final String projectedFields =
        JsonUtils.pojoToJson(
            Map.of("dimensions", generic.getDimensions(), "semanticFieldsTruncated", true));
    assertTrue(projectedFields.length() + contentChars <= 800);
    assertEquals(60, metric.getDimensions().size());
  }

  @Test
  void metricSemanticItemLimitAndAtomicFiltersLeaveTheConceptUnchanged() {
    final List<MetricDimension> dimensions = new ArrayList<>();
    for (int index = 0; index < 60; index++) {
      dimensions.add(new MetricDimension().withName("dimension_" + index));
    }
    final List<String> filters = List.of("status = '" + "x".repeat(600) + "'", "amount > 0");
    final ConceptContext concept = new ConceptContext().withFilters(filters);
    final GenericAssetContext generic =
        AIContextBuilder.buildMetricContext(
            new Metric().withDimensions(dimensions), concept, true, false);
    final AIContext context =
        new AIContext()
            .withAssetContext(new AssetContext().withGeneric(generic).withConceptContext(concept));
    new AIContextBuilder(Entity.METRIC, "revenue")
        .withMetricSemantics(true)
        .applyKnowledgeBudget(context);
    assertEquals(50, generic.getDimensions().size());
    assertEquals(filters, generic.getFilters());
    assertTrue(generic.getSemanticFieldsTruncated());

    generic.withFilters(List.of("x".repeat(900), "amount > 0"));
    new AIContextBuilder(Entity.METRIC, "revenue")
        .withMetricSemantics(true)
        .withKnowledgeBudget(800)
        .applyKnowledgeBudget(context);
    assertNull(generic.getFilters(), "a partial SQL conjunction must never be returned");
    assertEquals(filters, concept.getFilters());
    assertTrue(generic.getSemanticFieldsTruncated());
    assertTrue(AIContextBuilder.metricSemanticChars(generic) <= 800);
  }

  @Test
  void aSingleOversizedSemanticValueIsOmittedWithoutClippingSql() {
    final MetricDimension oversized =
        new MetricDimension().withName("oversized").withExpression("x".repeat(10_000));
    final GenericAssetContext generic =
        AIContextBuilder.buildMetricContext(
            new Metric()
                .withDimensions(List.of(oversized))
                .withMeasures(List.of(new MetricMeasure().withName("amount"))),
            new ConceptContext(),
            true,
            false);
    final AIContext context =
        new AIContext().withAssetContext(new AssetContext().withGeneric(generic));

    new AIContextBuilder(Entity.METRIC, "revenue")
        .withMetricSemantics(true)
        .withKnowledgeBudget(800)
        .applyKnowledgeBudget(context);

    assertNull(generic.getDimensions());
    assertEquals("amount", generic.getMeasures().getFirst().getName());
    assertTrue(generic.getSemanticFieldsTruncated());
    assertEquals(10_000, oversized.getExpression().length());
    assertTrue(JsonUtils.pojoToJson(generic).length() < 800);
  }

  @Test
  void metricSemanticProjectionIsOptInForTheLegacyKnowledgeBudget() {
    final GenericAssetContext generic =
        AIContextBuilder.buildMetricContext(
            new Metric()
                .withDimensions(
                    List.of(
                        new MetricDimension().withName("region").withExpression("x".repeat(400)))),
            new ConceptContext(),
            true,
            false);
    final KnowledgeItem attached = knowledgeItem("related", "x".repeat(600));
    final AIContext context =
        new AIContext()
            .withAssetContext(new AssetContext().withGeneric(generic))
            .withMetrics(List.of(attached));

    new AIContextBuilder(Entity.METRIC, "revenue")
        .withKnowledgeBudget(800)
        .applyKnowledgeBudget(context);

    assertEquals("x".repeat(600), attached.getContent());
    assertNull(generic.getDimensions());
    assertNull(generic.getSemanticFieldsTruncated());
  }

  @Test
  void upstreamRelatedMetricsLimitMarksTheProjectionIncomplete() {
    assertRelatedMetricScan(50, null);
    assertRelatedMetricScan(51, Boolean.TRUE);
  }

  private static void assertRelatedMetricScan(final int count, final Boolean expectedTruncation) {
    final List<EntityReference> references =
        IntStream.range(0, count)
            .mapToObj(index -> new EntityReference().withFullyQualifiedName("metric_" + index))
            .toList();
    final AIContextBuilder.ResolvedMetrics resolved =
        AIContextBuilder.resolveBoundedMetrics(
            references,
            references,
            ref -> new KnowledgeItem().withFullyQualifiedName(ref.getFullyQualifiedName()),
            batch -> true);
    final GenericAssetContext generic = fitRelatedMetricProjection(references, resolved);

    assertEquals(50, generic.getRelatedMetrics().size());
    assertEquals(expectedTruncation, generic.getSemanticFieldsTruncated());
    assertFalse(generic.getRelatedMetrics().contains("metric_50"));
  }

  private static GenericAssetContext fitRelatedMetricProjection(
      final List<EntityReference> references, final AIContextBuilder.ResolvedMetrics resolved) {
    final GenericAssetContext generic =
        AIContextBuilder.buildMetricContext(
            new Metric().withRelatedMetrics(references),
            new ConceptContext().withMetrics(resolved.items()),
            true,
            resolved.omittedVisibleRelation());
    final AIContext context =
        new AIContext().withAssetContext(new AssetContext().withGeneric(generic));
    new AIContextBuilder(Entity.METRIC, "revenue")
        .withMetricSemantics(true)
        .applyKnowledgeBudget(context);
    return generic;
  }

  @Test
  void filteredRelatedMetricsDoNotSignalTruncation() {
    final List<EntityReference> references =
        IntStream.range(0, 151)
            .mapToObj(index -> new EntityReference().withFullyQualifiedName("metric_" + index))
            .toList();
    final List<Integer> batchSizes = new ArrayList<>();
    final AIContextBuilder.ResolvedMetrics resolved =
        AIContextBuilder.resolveBoundedMetrics(
            references,
            references,
            ref -> null,
            batch -> {
              batchSizes.add(batch.size());
              return false;
            });
    final GenericAssetContext generic = fitRelatedMetricProjection(references, resolved);

    assertNull(generic.getRelatedMetrics());
    assertNull(generic.getSemanticFieldsTruncated());
    assertEquals(List.of(50, 50), batchSizes);
  }

  @Test
  void visibleOmissionAfterHiddenBatchStillMarksTheProjectionIncomplete() {
    final List<EntityReference> references =
        IntStream.range(0, 151)
            .mapToObj(index -> new EntityReference().withFullyQualifiedName("metric_" + index))
            .toList();
    final EntityReference omittedVisible = references.get(100);
    final List<Integer> batchSizes = new ArrayList<>();
    final AIContextBuilder.ResolvedMetrics resolved =
        AIContextBuilder.resolveBoundedMetrics(
            references,
            references,
            ref -> new KnowledgeItem().withFullyQualifiedName(ref.getFullyQualifiedName()),
            batch -> {
              batchSizes.add(batch.size());
              return batch.contains(omittedVisible);
            });
    final GenericAssetContext generic = fitRelatedMetricProjection(references, resolved);

    assertEquals(50, generic.getRelatedMetrics().size());
    assertFalse(generic.getRelatedMetrics().contains(omittedVisible.getFullyQualifiedName()));
    assertTrue(generic.getSemanticFieldsTruncated());
    assertEquals(List.of(50, 50), batchSizes);
  }

  @Test
  void keepsTheCompleteFilterWhenItsSerializedProjectionFits() {
    final List<String> filters = List.of("x".repeat(750));
    final GenericAssetContext generic = new GenericAssetContext().withFilters(filters);
    final AIContext context =
        new AIContext().withAssetContext(new AssetContext().withGeneric(generic));

    new AIContextBuilder(Entity.METRIC, "revenue")
        .withMetricSemantics(true)
        .withKnowledgeBudget(800)
        .applyKnowledgeBudget(context);

    assertEquals(filters, generic.getFilters());
    assertEquals(766, JsonUtils.pojoToJson(Map.of("filters", generic.getFilters())).length());
    assertNull(generic.getSemanticFieldsTruncated());
  }

  @Test
  void legacyMetricContextOmitsProjectionOnlyDeclarations() {
    final Metric metric =
        new Metric()
            .withMetricExpression(new MetricExpression().withCode("SUM(amount)"))
            .withDimensions(List.of(new MetricDimension().withName("region")));
    final GenericAssetContext generic =
        AIContextBuilder.buildMetricContext(metric, new ConceptContext(), false, true);

    assertEquals("SUM(amount)", generic.getDefinition());
    assertNull(generic.getDimensions());
    assertNull(generic.getSemanticFieldsTruncated());
  }

  private Table sampleTable() {
    Column id =
        new Column()
            .withName("id")
            .withDataType(ColumnDataType.BIGINT)
            .withConstraint(ColumnConstraint.PRIMARY_KEY);
    Column customerId =
        new Column()
            .withName("customer_id")
            .withDataType(ColumnDataType.BIGINT)
            .withDataTypeDisplay("bigint")
            .withDescription("FK to customers")
            .withTags(
                List.of(
                    new TagLabel()
                        .withSource(TagLabel.TagSource.GLOSSARY)
                        .withTagFQN("Business.CustomerId")));
    TableConstraint fk =
        new TableConstraint()
            .withConstraintType(TableConstraint.ConstraintType.FOREIGN_KEY)
            .withColumns(List.of("customer_id"))
            .withReferredColumns(List.of(CUSTOMERS_ID_FQN))
            .withRelationshipType(TableConstraint.RelationshipType.MANY_TO_ONE);
    TableJoins joins =
        new TableJoins()
            .withColumnJoins(
                List.of(
                    new ColumnJoin()
                        .withColumnName("customer_id")
                        .withJoinedWith(
                            List.of(
                                new JoinedWith()
                                    .withFullyQualifiedName(CUSTOMERS_ID_FQN)
                                    .withJoinCount(128)))));
    TablePartition partition =
        new TablePartition()
            .withColumns(List.of(new PartitionColumnDetails().withColumnName("created_at")));
    return new Table()
        .withName("orders")
        .withColumns(List.of(id, customerId))
        .withTableConstraints(List.of(fk))
        .withJoins(joins)
        .withTablePartition(partition)
        .withTags(
            List.of(
                new TagLabel().withSource(TagLabel.TagSource.GLOSSARY).withTagFQN("Business.Order"),
                new TagLabel()
                    .withSource(TagLabel.TagSource.CLASSIFICATION)
                    .withTagFQN("PII.None")));
  }

  private KnowledgeItem knowledgeItem(String name, String content) {
    return new KnowledgeItem()
        .withType(KnowledgeItem.Type.PAGE)
        .withName(name)
        .withFullyQualifiedName("kb." + name)
        .withContent(content);
  }

  @Test
  void structuralPreview_outlinesHeadingsPlusLeadParagraph() {
    String body =
        "Revenue recognition handbook opening paragraph.\n\n"
            + "## Recognition timing\n\nRecognize revenue when earned.\n\n"
            + "## Refund exclusions\n\nExclude refunded orders.";
    String preview = AIContextBuilder.structuralPreview(body, 800);
    assertTrue(
        preview.contains("Revenue recognition handbook opening paragraph"),
        "preview must lead with the first non-heading paragraph");
    assertTrue(
        preview.contains("Sections: Recognition timing · Refund exclusions"),
        "preview must outline the body's headings so the agent can judge relevance");
  }

  @Test
  void structuralPreview_shortNoHeadingContentIsReturnedAsIs() {
    assertEquals(
        "A single short definition.",
        AIContextBuilder.structuralPreview("A single short definition.", 800));
  }

  @Test
  void excerpt_boundsOnWordBoundaryAndLeavesShortContentAlone() {
    assertEquals("short body", AIContextBuilder.excerpt("short body", 100));
    String lead = AIContextBuilder.excerpt("alpha beta gamma delta epsilon", 12);
    assertTrue(lead.endsWith("…"), "excerpt must be marked with an ellipsis");
    assertTrue(lead.length() <= 13, "excerpt must respect the char bound");
    assertTrue(!lead.contains("epsilon"), "excerpt must drop the tail");
  }

  @Test
  void excerpt_zeroOrNegativeLimitYieldsEmptyWithoutCrashing() {
    assertEquals("", AIContextBuilder.excerpt("lead paragraph", 0));
    assertEquals("", AIContextBuilder.excerpt("lead paragraph", -3));
  }

  @Test
  void structuralPreview_outlineExhaustingTheLimitDoesNotCrash() {
    String body = "Lead paragraph.\n\n## Recognition timing\n\n## Refund exclusions";
    // Limit exactly at the outline's length: the lead's excerpt allowance drops to 0.
    String preview = AIContextBuilder.structuralPreview(body, 40);
    assertTrue(preview.contains("Sections:"), "outline still renders when the lead is elided");
  }

  @Test
  void structuralPreview_neverExceedsTheLimit() {
    String body =
        "Lead paragraph about revenue recognition.\n\n"
            + "## Recognition timing\n\n## Refund exclusions\n\n"
            + "## Territory rules\n\n## Reseller margins";
    for (int limit : new int[] {20, 40, 120, 800}) {
      String preview = AIContextBuilder.structuralPreview(body, limit);
      assertTrue(
          preview.length() <= limit,
          "preview must respect the limit (" + limit + "), was " + preview.length());
    }
    String bounded = AIContextBuilder.structuralPreview(body, 20);
    assertTrue(bounded.contains("Sections:"), "bounded outline still names the section list");
  }

  @Test
  void canViewKnowledge_failsClosedAndAllowsInternalCallers() {
    Authorizer authorizer = mock(Authorizer.class);
    SecurityContext securityContext = mock(SecurityContext.class);

    doThrow(new AuthorizationException("denied"))
        .when(authorizer)
        .authorize(eq(securityContext), any(OperationContext.class), any());
    assertFalse(
        AIContextBuilder.canViewKnowledge(
            authorizer,
            securityContext,
            Entity.TABLE,
            "svc.db.sch.upstream",
            MetadataOperation.VIEW_TESTS),
        "authorization denial hides the upstream");

    reset(authorizer);
    doThrow(new IllegalStateException("policy store hiccup"))
        .when(authorizer)
        .authorize(any(), any(), any());
    assertFalse(
        AIContextBuilder.canViewKnowledge(
            authorizer,
            securityContext,
            Entity.TABLE,
            "svc.db.sch.upstream",
            MetadataOperation.VIEW_TESTS),
        "non-authorization errors fail closed");

    assertTrue(
        AIContextBuilder.canViewKnowledge(
            authorizer, null, Entity.TABLE, "svc.db.sch.upstream", MetadataOperation.VIEW_TESTS),
        "server-internal callers (no security context) are not filtered");
  }

  @Test
  void applyKnowledgeBudget_keepsShortItemsFullAndExcerptsOversized() {
    KnowledgeItem term = knowledgeItem("term", "x".repeat(100));
    KnowledgeItem metric = knowledgeItem("metric", "y".repeat(100));
    KnowledgeItem article = knowledgeItem("article", "z".repeat(4000));
    AIContext context =
        new AIContext()
            .withGlossaryTerms(List.of(term))
            .withMetrics(List.of(metric))
            .withArticles(List.of(article));

    new AIContextBuilder("table", "svc.db.sch.orders").applyKnowledgeBudget(context);

    assertTrue(
        term.getContentTruncated() == null || !term.getContentTruncated(), "term stays full");
    assertEquals(100, term.getContent().length());
    assertTrue(Boolean.TRUE.equals(article.getContentTruncated()), "oversized article excerpted");
    assertTrue(
        article.getContent().length() <= AIContextBuilder.EXCERPT_CHARS + 1,
        "excerpted article bounded to the excerpt length");
  }

  @Test
  void applyKnowledgeBudget_usesTheTopIndexedPassageForGlossaryTerms() {
    KnowledgeItem term =
        knowledgeItem("refunds", "z".repeat(4000)).withType(KnowledgeItem.Type.GLOSSARY_TERM);
    UUID termId = UUID.randomUUID();
    VectorIndexService vectorService = mock(VectorIndexService.class);
    when(vectorService.searchChunksByParent(termId.toString(), "refund window", 1, null))
        .thenReturn(List.of("Refunds are accepted within 30 days."));
    SearchRepository searchRepository = mock(SearchRepository.class);
    when(searchRepository.isVectorEmbeddingEnabled()).thenReturn(true);
    when(searchRepository.getVectorIndexService()).thenReturn(vectorService);

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(Entity::getSearchRepository).thenReturn(searchRepository);
      entity
          .when(
              () ->
                  Entity.getEntityReferenceByName(
                      Entity.GLOSSARY_TERM, term.getFullyQualifiedName(), Include.NON_DELETED))
          .thenReturn(new EntityReference().withId(termId));

      new AIContextBuilder("table", "svc.db.sch.orders")
          .withQuery("refund window")
          .applyKnowledgeBudget(new AIContext().withGlossaryTerms(List.of(term)));
    }

    assertEquals("Refunds are accepted within 30 days.", term.getContent());
    assertTrue(term.getContentTruncated());
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void applyKnowledgeBudget_skipsImageOnlyArticleHits(boolean hasReadableHit) {
    String lead = "Start with policy.";
    String answer = "Refunds are accepted within 30 days.";
    String diagram = "<img src=\"data:image/png;base64,AAAA\">";
    // The labels, opening diagram and prose fill chunk 1, leaving an image-only chunk 2.
    Page page =
        new Page()
            .withId(UUID.randomUUID())
            .withName("article")
            .withFullyQualifiedName("kb.article")
            .withDescription(
                "<p>"
                    + diagram
                    + "</p>\n\n"
                    + lead
                    + "\n\n"
                    + answer
                    + " "
                    + "detail ".repeat(366)
                    + diagram);
    EntityReference reference = new EntityReference().withType(Entity.PAGE).withId(page.getId());
    Page indexedPage = spy(page);
    when(indexedPage.getEntityReference()).thenReturn(reference);
    PageBodyTextContributor.INSTANCE.register();
    List<Map<String, Object>> chunks =
        VectorDocBuilder.fromEntityReusingEmbeddings(
            indexedPage, Map.of(0, new float[] {1}, 1, new float[] {1}));
    assertEquals(2, chunks.size());
    String imageHit = (String) chunks.getLast().get("textToLLMContext");
    assertTrue(imageHit.contains(diagram));
    assertFalse(imageHit.contains(answer));
    List<String> hits =
        hasReadableHit
            ? List.of(imageHit, (String) chunks.getFirst().get("textToLLMContext"))
            : List.of(imageHit);
    KnowledgeItem article =
        knowledgeItem(page.getName(), PromptText.forBudgetedArticleRead(page.getDescription()))
            .withId(page.getId());

    VectorIndexService vectorService = mock(VectorIndexService.class);
    when(vectorService.searchChunksByParent(
            eq(page.getId().toString()), eq("refund window"), anyInt(), isNull()))
        .thenAnswer(invocation -> hits.stream().limit(invocation.<Integer>getArgument(2)).toList());
    SearchRepository searchRepository = mock(SearchRepository.class);
    when(searchRepository.isVectorEmbeddingEnabled()).thenReturn(true);
    when(searchRepository.getVectorIndexService()).thenReturn(vectorService);

    try (MockedStatic<Entity> entity = mockStatic(Entity.class)) {
      entity.when(Entity::getSearchRepository).thenReturn(searchRepository);
      entity
          .when(() -> Entity.getEntity(Entity.PAGE, page.getId(), "", Include.NON_DELETED))
          .thenReturn(page);

      new AIContextBuilder("table", "svc.db.sch.orders")
          .withQuery("refund window")
          .applyKnowledgeBudget(new AIContext().withArticles(List.of(article)));
    }

    String excerpt = article.getContent();
    assertTrue(article.getContentTruncated());
    assertTrue(excerpt.length() <= AIContextBuilder.EXCERPT_CHARS);
    assertFalse(excerpt.contains("base64"));
    assertFalse(excerpt.contains("chunk 2/2"));
    if (hasReadableHit) {
      assertTrue(excerpt.startsWith(lead));
      assertTrue(excerpt.contains(answer));
    } else {
      assertEquals(lead, excerpt);
    }
  }

  @Test
  void resolveColumnGlossary_loadsEachTermOnceButBudgetsEveryColumnIndependently() {
    Map<String, Integer> loads = new HashMap<>();
    GlossaryTerm amount =
        new GlossaryTerm()
            .withId(UUID.randomUUID())
            .withName("Amount")
            .withFullyQualifiedName("Business.Amount")
            .withDescription("a".repeat(300));
    GlossaryTerm currency =
        new GlossaryTerm()
            .withId(UUID.randomUUID())
            .withName("Currency")
            .withFullyQualifiedName("Business.Currency")
            .withDescription("c".repeat(300));
    Map<String, GlossaryTerm> visible =
        Map.of(amount.getFullyQualifiedName(), amount, currency.getFullyQualifiedName(), currency);
    List<FieldContext> columns =
        List.of(
            fieldWithTerms("gross", "Business.Amount"),
            fieldWithTerms("net", "Business.Amount", "Business.Currency"),
            fieldWithTerms("tax", "Business.Amount", "Restricted.Secret"));

    AIContextBuilder.resolveColumnGlossary(
        columns,
        termFqn -> {
          loads.merge(termFqn, 1, Integer::sum);
          return visible.get(termFqn);
        });

    assertEquals(
        Map.of("Business.Amount", 1, "Business.Currency", 1, "Restricted.Secret", 1), loads);
    assertEquals(
        List.of("Business.Amount"),
        columns.get(2).getGlossaryTerms().stream()
            .map(KnowledgeItem::getFullyQualifiedName)
            .toList());
    assertNotSame(
        columns.get(0).getGlossaryTerms().getFirst(), columns.get(1).getGlossaryTerms().getFirst());

    new AIContextBuilder("table", "svc.db.sch.orders")
        .withKnowledgeBudget(AIContextBuilder.EXCERPT_CHARS)
        .applyKnowledgeBudget(
            new AIContext()
                .withAssetContext(
                    new AssetContext().withTable(new TableContext().withColumns(columns))));

    assertEquals(300, columns.get(0).getGlossaryTerms().getFirst().getContent().length());
    assertNull(columns.get(2).getGlossaryTerms().getFirst().getContent());
  }

  private static FieldContext fieldWithTerms(String name, String... termFqns) {
    return new FieldContext()
        .withName(name)
        .withGlossaryTerms(
            Arrays.stream(termFqns)
                .map(
                    termFqn ->
                        new KnowledgeItem()
                            .withType(KnowledgeItem.Type.GLOSSARY_TERM)
                            .withFullyQualifiedName(termFqn))
                .toList());
  }

  @Test
  void applyKnowledgeBudget_omitsContentWhenBudgetExhausted() {
    KnowledgeItem first = knowledgeItem("a1", "z".repeat(4000));
    KnowledgeItem second = knowledgeItem("a2", "z".repeat(4000));
    AIContext context = new AIContext().withArticles(List.of(first, second));

    new AIContextBuilder("table", "svc.db.sch.orders")
        .withKnowledgeBudget(AIContextBuilder.EXCERPT_CHARS)
        .applyKnowledgeBudget(context);

    assertTrue(Boolean.TRUE.equals(first.getContentTruncated()), "first article excerpted");
    assertTrue(
        Boolean.TRUE.equals(second.getContentTruncated()), "second article marked truncated");
    assertTrue(second.getContent() == null, "second article content omitted (reference-only)");
  }

  @Test
  void isActivePill_admitsOnlyApprovedMemories() {
    assertTrue(
        AIContextBuilder.isActivePill(
            new ContextMemory().withEntityStatus(ContextMemoryStatus.APPROVED)));
    assertFalse(
        AIContextBuilder.isActivePill(
            new ContextMemory().withEntityStatus(ContextMemoryStatus.DRAFT)),
        "Draft memories are not settled knowledge");
    assertFalse(
        AIContextBuilder.isActivePill(
            new ContextMemory().withEntityStatus(ContextMemoryStatus.ARCHIVED)),
        "Archived memories must not reach agents as current context");
    assertFalse(
        AIContextBuilder.isActivePill(
            new ContextMemory().withEntityStatus(ContextMemoryStatus.REJECTED)),
        "Rejected memories were found to be wrong");
  }

  @Test
  void pillsForContext_dropsRetiredAndHiddenPillsBeforeTheCap() {
    List<ContextMemory> attached = new ArrayList<>();
    for (int i = 0; i < 20; i++) {
      attached.add(pill("retired-" + i, ContextMemoryStatus.REJECTED));
    }
    ContextMemory hidden = pill("hidden", ContextMemoryStatus.APPROVED);
    ContextMemory usable = pill("usable", ContextMemoryStatus.APPROVED);
    attached.add(hidden);
    attached.add(usable);

    List<ContextMemory> selected =
        AIContextBuilder.pillsForContext(
            attached, pills -> pills.stream().filter(pill -> pill != hidden).toList());

    assertEquals(List.of(usable), selected);
  }

  @Test
  void pillsForContext_capsTheUsablePills() {
    List<ContextMemory> attached = new ArrayList<>();
    for (int i = 0; i < 25; i++) {
      attached.add(pill("approved-" + i, ContextMemoryStatus.APPROVED));
    }

    assertEquals(20, AIContextBuilder.pillsForContext(attached, pills -> pills).size());
  }

  @Test
  void linkedDocuments_addTheirApprovedPillsAfterTheAssetsOwn() {
    ContextMemory own = pill("own", ContextMemoryStatus.APPROVED);
    ContextFile document = document(null, null);
    ContextMemory approved = pill("approved", ContextMemoryStatus.APPROVED);
    ContextMemory unapproved = pill("unapproved", ContextMemoryStatus.UNPROCESSED);

    List<ContextMemory> selected =
        AIContextBuilder.pillsForContext(
            AIContextBuilder.withLinkedDocumentPills(
                List.of(own),
                List.of(document),
                files -> files,
                ids ->
                    ids.equals(List.of(document.getId()))
                        ? List.of(approved, unapproved)
                        : List.of()),
            pills -> pills);

    assertEquals(List.of(own, approved), selected);
  }

  @Test
  void linkedDocuments_skipThoseTheCallerMayNotOpen() {
    ContextFile othersPrivate = document(MemoryVisibility.PRIVATE, "bob");
    ContextFile ownPrivate = document(MemoryVisibility.PRIVATE, "alice");
    ContextFile open = document(MemoryVisibility.ENTITY, "bob");
    List<UUID> asked = new ArrayList<>();

    AIContextBuilder.withLinkedDocumentPills(
        List.of(),
        List.of(othersPrivate, ownPrivate, open),
        files ->
            files.stream()
                .filter(file -> ContextFileVisibility.isVisibleToUser(file, "alice", false))
                .toList(),
        ids -> {
          asked.addAll(ids);
          return List.of();
        });

    assertEquals(List.of(ownPrivate.getId(), open.getId()), asked);
  }

  @Test
  void linkedDocuments_skipADeletedDocument() {
    ContextFile deleted = document(null, null).withDeleted(true);
    List<UUID> asked = new ArrayList<>();

    AIContextBuilder.withLinkedDocumentPills(
        List.of(),
        List.of(deleted),
        files -> files,
        ids -> {
          asked.addAll(ids);
          return List.of();
        });

    assertEquals(List.of(), asked);
  }

  @Test
  void linkedDocuments_shareTheAssetsPillCap() {
    List<ContextFile> documents =
        IntStream.range(0, 25).mapToObj(i -> document(null, null)).toList();
    List<ContextMemory> own =
        IntStream.range(0, 15)
            .mapToObj(i -> pill("own-" + i, ContextMemoryStatus.APPROVED))
            .toList();
    List<UUID> asked = new ArrayList<>();

    List<ContextMemory> selected =
        AIContextBuilder.pillsForContext(
            AIContextBuilder.withLinkedDocumentPills(
                own,
                documents,
                files -> files,
                ids -> {
                  asked.addAll(ids);
                  return ids.stream()
                      .map(id -> pill("doc-" + id, ContextMemoryStatus.APPROVED))
                      .toList();
                }),
            pills -> pills);

    assertEquals(25, asked.size());
    assertEquals(20, selected.size());
    assertEquals(own, selected.subList(0, 15));
  }

  @Test
  void linkedDocuments_reachApprovedPillsOfDocumentsPastTheFirstTwenty() {
    List<ContextFile> documents =
        IntStream.range(0, 25).mapToObj(i -> document(null, null)).toList();
    Set<UUID> withApproved =
        documents.subList(20, 25).stream().map(ContextFile::getId).collect(Collectors.toSet());

    List<ContextMemory> selected =
        AIContextBuilder.pillsForContext(
            AIContextBuilder.withLinkedDocumentPills(
                List.of(),
                documents,
                files -> files,
                ids ->
                    ids.stream()
                        .filter(withApproved::contains)
                        .map(id -> pill("doc-" + id, ContextMemoryStatus.APPROVED))
                        .toList()),
            pills -> pills);

    assertEquals(5, selected.size());
  }

  @Test
  void linkedDocuments_doNotRepeatAPillAlsoAttachedToTheAsset() {
    ContextMemory shared = pill("shared", ContextMemoryStatus.APPROVED);

    List<ContextMemory> merged =
        AIContextBuilder.withLinkedDocumentPills(
            List.of(shared), List.of(document(null, null)), files -> files, ids -> List.of(shared));

    assertEquals(List.of(shared), merged);
  }

  private static ContextFile document(MemoryVisibility visibility, String owner) {
    ContextFile file = new ContextFile().withId(UUID.randomUUID()).withName("doc");
    if (visibility != null) {
      file.withShareConfig(new MemoryShareConfig().withVisibility(visibility));
    }
    if (owner != null) {
      file.withOwners(
          List.of(
              new EntityReference()
                  .withType(Entity.USER)
                  .withName(owner)
                  .withId(UUID.randomUUID())));
    }
    return file;
  }

  private static ContextMemory pill(String name, ContextMemoryStatus status) {
    return new ContextMemory().withId(UUID.randomUUID()).withName(name).withEntityStatus(status);
  }

  @Test
  void stampStaleness_flagsNothingWhenSignalsHealthy() {
    KnowledgeItem item = knowledgeItem("NPI", "definition");
    AIContextBuilder.stampStaleness(item, 1000L, 900L, null, null);
    assertFalse(Boolean.TRUE.equals(item.getStale()), "fresh knowledge on a healthy asset");
    assertTrue(item.getStaleReasons().isEmpty(), "no reasons when nothing is flagged");
  }

  @Test
  void stampStaleness_flagsAssetUpdatedAfterKnowledge() {
    KnowledgeItem item = knowledgeItem("NPI", "definition");
    AIContextBuilder.stampStaleness(item, 1000L, 2000L, null, null);
    assertTrue(Boolean.TRUE.equals(item.getStale()));
    assertEquals(List.of("assetUpdatedAfterKnowledge"), item.getStaleReasons());
  }

  @Test
  void stampStaleness_flagsFailingAssetAndUpstreamDataQuality() {
    KnowledgeItem item = knowledgeItem("NPI", "definition");
    AIContextBuilder.stampStaleness(
        item, null, null, new DataQuality().withFailed(3), new DataQuality().withFailed(1));
    assertTrue(Boolean.TRUE.equals(item.getStale()));
    assertEquals(
        List.of("dataQualityFailing", "upstreamDataQualityFailing"), item.getStaleReasons());
  }

  @Test
  void stampStaleness_zeroFailuresAndMissingTimestampsAreNotStale() {
    KnowledgeItem item = knowledgeItem("NPI", "definition");
    AIContextBuilder.stampStaleness(
        item, null, null, new DataQuality().withFailed(0), new DataQuality().withFailed(0));
    assertFalse(Boolean.TRUE.equals(item.getStale()));
  }

  @Test
  void applyKnowledgeBudget_reservesCueRoomForStaleItems() {
    KnowledgeItem fresh = knowledgeItem("fresh", "z".repeat(4000));
    KnowledgeItem stale =
        knowledgeItem("stale", "z".repeat(4000))
            .withStale(true)
            .withStaleReasons(List.of("assetUpdatedAfterKnowledge"));
    AIContextBuilder builder =
        new AIContextBuilder("table", "svc.db.sch.orders")
            .withKnowledgeBudget(AIContextBuilder.EXCERPT_CHARS);

    AIContext freshContext = new AIContext().withArticles(List.of(fresh));
    AIContext staleContext = new AIContext().withArticles(List.of(stale));
    builder.applyKnowledgeBudget(freshContext);
    builder.applyKnowledgeBudget(staleContext);

    assertTrue(Boolean.TRUE.equals(fresh.getContentTruncated()));
    assertTrue(Boolean.TRUE.equals(stale.getContentTruncated()));
    // Invariant: rendered cue + excerpt stays within the fresh item's budget share (exact sizing,
    // not an estimate).
    assertTrue(
        stale.getContent().length() + AIContextMarkdown.staleCue(stale).length()
            <= fresh.getContent().length() + 1,
        "stale excerpt plus its rendered cue stays within the budget share");
  }

  @Test
  void applyKnowledgeBudget_chargesStaleCueAgainstTheSharedPool() {
    // Two stale items share a small budget: the cue of item 1 must be charged to the pool, or the
    // bundle's rendered total (content + cues) exceeds the configured budget.
    KnowledgeItem first =
        knowledgeItem("first", "z".repeat(4000))
            .withStale(true)
            .withStaleReasons(List.of("assetUpdatedAfterKnowledge"));
    KnowledgeItem second =
        knowledgeItem("second", "z".repeat(4000))
            .withStale(true)
            .withStaleReasons(List.of("assetUpdatedAfterKnowledge"));
    AIContext context = new AIContext().withArticles(List.of(first, second));

    new AIContextBuilder("table", "svc.db.sch.orders")
        .withKnowledgeBudget(AIContextBuilder.EXCERPT_CHARS)
        .applyKnowledgeBudget(context);

    String renderedFirst = AIContextMarkdown.staleCue(first);
    assertTrue(Boolean.TRUE.equals(first.getContentTruncated()));
    assertTrue(
        first.getContent().length() + renderedFirst.length() <= AIContextBuilder.EXCERPT_CHARS,
        "first stale item's excerpt + cue fits the budget");
    assertTrue(Boolean.TRUE.equals(second.getContentTruncated()));
    assertTrue(
        second.getContent() == null,
        "second item omitted once the first item's excerpt + cue consumed the pool");
    // The omitted item renders no cue (it is only charged/rendered alongside visible content).
    StringBuilder markdown = new StringBuilder();
    AIContextMarkdown.appendKnowledgeSection(
        markdown, "Knowledge", List.of(first, second), "#", true);
    assertEquals(
        1,
        markdown.toString().split("⚠ Stale", -1).length - 1,
        "exactly one cue renders — the omitted item carries no unbudgeted cue");
  }

  @Test
  void appendKnowledgeSection_rendersTrustCueOnlyForStaleItems() {
    KnowledgeItem stale =
        knowledgeItem("NPI", "definition")
            .withStale(true)
            .withStaleReasons(List.of("assetUpdatedAfterKnowledge"));
    KnowledgeItem fresh = knowledgeItem("MRR", "metric definition");
    StringBuilder markdown = new StringBuilder();

    AIContextMarkdown.appendKnowledgeSection(
        markdown, "Knowledge", List.of(stale, fresh), "#", true);

    String rendered = markdown.toString();
    assertTrue(
        rendered.contains("⚠ Stale — assetUpdatedAfterKnowledge"),
        "stale item carries a trust cue naming the reasons");
    assertEquals(
        1, rendered.split("⚠ Stale", -1).length - 1, "cue is rendered for stale items only");
  }

  @Test
  void extractForeignKeys_capturesReferredColumnsAndCardinality() {
    List<ForeignKey> foreignKeys = AIContextBuilder.extractForeignKeys(sampleTable());
    assertEquals(1, foreignKeys.size());
    ForeignKey fk = foreignKeys.get(0);
    assertEquals(List.of("customer_id"), fk.getColumns());
    assertEquals(List.of(CUSTOMERS_ID_FQN), fk.getReferredColumns());
    assertEquals("MANY_TO_ONE", fk.getRelationshipType());
  }

  @Test
  void extractPrimaryKey_readsColumnLevelConstraint() {
    assertEquals(List.of("id"), AIContextBuilder.extractPrimaryKey(sampleTable()));
  }

  @Test
  void extractJoins_capturesFrequentlyJoinedColumns() {
    List<JoinHint> joins = AIContextBuilder.extractJoins(sampleTable());
    assertEquals(1, joins.size());
    JoinHint hint = joins.get(0);
    assertEquals("customer_id", hint.getColumn());
    assertEquals(CUSTOMERS_ID_FQN, hint.getJoinedWith());
    assertEquals(128, hint.getJoinCount());
  }

  @Test
  void extractPartitionColumns_readsPartitionDetails() {
    assertEquals(List.of("created_at"), AIContextBuilder.extractPartitionColumns(sampleTable()));
  }

  @Test
  void collectAssetGlossaryFqns_keepsColumnBindingsOutOfTableDefinitions() {
    Set<String> fqns = AIContextBuilder.collectAssetGlossaryFqns(sampleTable());
    assertTrue(fqns.contains("Business.Order"), "table-level glossary term missing");
    assertFalse(fqns.contains("Business.CustomerId"), "column term flattened into table context");
    assertTrue(fqns.stream().noneMatch(f -> f.startsWith("PII.")), "classification tag leaked in");
    assertEquals(1, fqns.size());
  }

  @Test
  void collectGlossaryFqns_keepsColumnOnlyAndNestedColumnTermsForTheBatch() {
    Column nested =
        new Column()
            .withName("payload")
            .withDataType(ColumnDataType.STRUCT)
            .withChildren(
                List.of(
                    new Column()
                        .withName("amount")
                        .withDataType(ColumnDataType.BIGINT)
                        .withTags(
                            List.of(
                                new TagLabel()
                                    .withSource(TagLabel.TagSource.GLOSSARY)
                                    .withTagFQN("Business.Amount")))));
    Table table = sampleTable();
    List<Column> columns = new ArrayList<>(table.getColumns());
    columns.add(nested);
    table.withTags(List.of()).withColumns(columns);

    assertEquals(
        List.of("Business.CustomerId", "Business.Amount"),
        List.copyOf(AIContextBuilder.collectGlossaryFqns(table)));
    assertTrue(AIContextBuilder.collectAssetGlossaryFqns(table).isEmpty());
  }

  @Test
  void toFieldContexts_mapsNameTypeAndConstraint() {
    List<FieldContext> fields = AIContextBuilder.toFieldContexts(sampleTable().getColumns());
    assertEquals(2, fields.size());
    assertEquals("id", fields.get(0).getName());
    assertEquals("PRIMARY_KEY", fields.get(0).getConstraint());
    assertEquals("bigint", fields.get(1).getDataType());
  }

  @Test
  void toFieldContexts_carriesRawDataTypeEnumAlongsideDisplayType() {
    List<FieldContext> fields = AIContextBuilder.toFieldContexts(sampleTable().getColumns());
    // customer_id has a display type ("bigint") that wins for dataType; the raw enum name must
    // still be available for programmatic type branching.
    assertEquals("bigint", fields.get(1).getDataType());
    assertEquals("BIGINT", fields.get(1).getDataTypeEnum());
    assertEquals("BIGINT", fields.get(0).getDataTypeEnum());
  }

  @Test
  void edgeContexts_capturesColumnMappingsAndFunctions() {
    UUID sourceId = UUID.fromString("11111111-1111-1111-1111-111111111111");
    UUID targetId = UUID.fromString("22222222-2222-2222-2222-222222222222");
    ColumnLineage mapping =
        new ColumnLineage()
            .withFromColumns(List.of("svc.db.raw.orders.balance"))
            .withToColumn("svc.db.analytics.orders.amount")
            .withFunction("SUM");
    Edge edge =
        new Edge()
            .withFromEntity(sourceId)
            .withToEntity(targetId)
            .withLineageDetails(new LineageDetails().withColumnsLineage(List.of(mapping)));
    EntityLineage lineage =
        new EntityLineage()
            .withNodes(
                List.of(
                    new EntityReference()
                        .withId(sourceId)
                        .withFullyQualifiedName("svc.db.raw.orders")))
            .withUpstreamEdges(List.of(edge));

    List<LineageEdgeContext> contexts = AIContextBuilder.edgeContexts(lineage, true);

    assertEquals(1, contexts.size());
    assertEquals("svc.db.raw.orders", contexts.getFirst().getFullyQualifiedName());
    assertEquals(List.of(mapping), contexts.getFirst().getColumns());
    assertEquals("SUM", contexts.getFirst().getColumns().getFirst().getFunction());
  }

  @Test
  void edgeContexts_capsColumnMappingsAtThePerEdgeLimit() {
    UUID sourceId = UUID.fromString("11111111-1111-1111-1111-111111111111");
    List<ColumnLineage> mappings = new ArrayList<>();
    for (int index = 0; index < 30; index++) {
      mappings.add(
          new ColumnLineage()
              .withFromColumns(List.of("source.column_" + index))
              .withToColumn("target.column_" + index));
    }
    EntityLineage lineage =
        new EntityLineage()
            .withNodes(
                List.of(
                    new EntityReference()
                        .withId(sourceId)
                        .withFullyQualifiedName("svc.db.raw.orders")))
            .withUpstreamEdges(
                List.of(
                    new Edge()
                        .withFromEntity(sourceId)
                        .withToEntity(UUID.randomUUID())
                        .withLineageDetails(new LineageDetails().withColumnsLineage(mappings))));

    LineageEdgeContext context = AIContextBuilder.edgeContexts(lineage, true).getFirst();
    List<ColumnLineage> columns = context.getColumns();

    assertEquals(AIContextBuilder.MAX_COLUMN_MAPPINGS_PER_EDGE, columns.size());
    assertEquals("target.column_24", columns.getLast().getToColumn());
    assertTrue(Boolean.TRUE.equals(context.getColumnsTruncated()));
  }

  @Test
  void edgeContexts_doesNotMarkMappingsAtTheCapAsTruncated() {
    UUID sourceId = UUID.fromString("11111111-1111-1111-1111-111111111111");
    List<ColumnLineage> mappings = new ArrayList<>();
    for (int index = 0; index < AIContextBuilder.MAX_COLUMN_MAPPINGS_PER_EDGE; index++) {
      mappings.add(
          new ColumnLineage()
              .withFromColumns(List.of("source.column_" + index))
              .withToColumn("target.column_" + index));
    }
    EntityLineage lineage =
        new EntityLineage()
            .withNodes(
                List.of(
                    new EntityReference()
                        .withId(sourceId)
                        .withFullyQualifiedName("svc.db.raw.orders")))
            .withUpstreamEdges(
                List.of(
                    new Edge()
                        .withFromEntity(sourceId)
                        .withToEntity(UUID.randomUUID())
                        .withLineageDetails(new LineageDetails().withColumnsLineage(mappings))));

    LineageEdgeContext context = AIContextBuilder.edgeContexts(lineage, true).getFirst();

    assertEquals(AIContextBuilder.MAX_COLUMN_MAPPINGS_PER_EDGE, context.getColumns().size());
    assertNull(context.getColumnsTruncated());
  }

  @Test
  void edgeContexts_leavesColumnsNullWhenLineageDetailsAreAbsent() {
    UUID sourceId = UUID.fromString("11111111-1111-1111-1111-111111111111");
    EntityLineage lineage =
        new EntityLineage()
            .withNodes(
                List.of(
                    new EntityReference()
                        .withId(sourceId)
                        .withFullyQualifiedName("svc.db.raw.orders")))
            .withUpstreamEdges(
                List.of(new Edge().withFromEntity(sourceId).withToEntity(UUID.randomUUID())));

    List<LineageEdgeContext> contexts = AIContextBuilder.edgeContexts(lineage, true);

    assertNull(contexts.getFirst().getColumns());
  }

  @Test
  void edgeContexts_leavesColumnsNullWhenColumnMappingsAreEmpty() {
    UUID sourceId = UUID.fromString("11111111-1111-1111-1111-111111111111");
    EntityLineage lineage =
        new EntityLineage()
            .withNodes(
                List.of(
                    new EntityReference()
                        .withId(sourceId)
                        .withFullyQualifiedName("svc.db.raw.orders")))
            .withUpstreamEdges(
                List.of(
                    new Edge()
                        .withFromEntity(sourceId)
                        .withToEntity(UUID.randomUUID())
                        .withLineageDetails(new LineageDetails().withColumnsLineage(List.of()))));

    List<LineageEdgeContext> contexts = AIContextBuilder.edgeContexts(lineage, true);

    assertNull(contexts.getFirst().getColumns());
  }

  @Test
  void edgeContexts_dropsEdgesWhoseNeighborNodeCannotBeResolved() {
    EntityLineage lineage =
        new EntityLineage()
            .withNodes(List.of())
            .withUpstreamEdges(
                List.of(
                    new Edge().withFromEntity(UUID.randomUUID()).withToEntity(UUID.randomUUID())));

    assertTrue(AIContextBuilder.edgeContexts(lineage, true).isEmpty());
  }

  @Test
  void metricContent_combinesDescriptionAndExpressionCode() {
    Metric metric =
        new Metric()
            .withName("Revenue")
            .withDescription("Total revenue from completed orders.")
            .withMetricExpression(
                new MetricExpression().withCode("SUM(amount) WHERE status = 'completed'"));
    String content = AIContextBuilder.metricContent(metric);
    assertTrue(content.contains("Total revenue from completed orders."), "missing description");
    assertTrue(
        content.contains("SUM(amount) WHERE status = 'completed'"), "missing expression code");
  }

  @Test
  void unescapeRichText_decodesHtmlEntitiesFromBlockEditorContent() {
    assertEquals(
        "```\ncode\n```",
        AIContextBuilder.unescapeRichText("&#96;&#96;&#96;\ncode\n&#96;&#96;&#96;"),
        "backtick entities must decode to a real markdown code fence");
    assertEquals(
        "aum >= 250k for the bank's clients",
        AIContextBuilder.unescapeRichText("aum &gt;&#61; 250k for the bank&#39;s clients"),
        "operator and apostrophe entities must decode");
  }

  @Test
  void unescapeRichText_leavesPlainTextNullAndBareAmpersandUntouched() {
    assertEquals("R&D spend", AIContextBuilder.unescapeRichText("R&D spend"));
    assertEquals("", AIContextBuilder.unescapeRichText(""));
    assertNull(AIContextBuilder.unescapeRichText(null));
  }

  @Test
  void metricContent_unescapesDescriptionAndPreservesExpressionCode() {
    Metric metric =
        new Metric()
            .withName("HighValue")
            .withDescription("Flag when deposits &gt;&#61; 50k for the bank&#39;s book.")
            .withMetricExpression(new MetricExpression().withCode("SUM(deposit) >= 50000"));
    String content = AIContextBuilder.metricContent(metric);
    assertTrue(
        content.contains("deposits >= 50k for the bank's book."),
        "metric description entities must be unescaped");
    assertTrue(content.contains("SUM(deposit) >= 50000"), "expression code must pass through raw");
  }

  @Test
  void toFieldContexts_unescapesColumnDescriptionEntities() {
    Column column =
        new Column()
            .withName("value_segment")
            .withDataType(ColumnDataType.VARCHAR)
            .withDescription(
                "private_banking when aum &gt;&#61; 250k, else the bank&#39;s default");
    FieldContext field = AIContextBuilder.toFieldContexts(List.of(column)).getFirst();
    assertEquals(
        "private_banking when aum >= 250k, else the bank's default", field.getDescription());
  }

  @Test
  void toDataModelContext_prefersCompiledSqlAndMapsMeta() {
    DataModel dataModel =
        new DataModel()
            .withModelType(DataModel.ModelType.DBT)
            .withPath("models/marts/core/dim_customers.sql")
            .withDbtSourceProject("banking_redshift")
            .withSql("SELECT * FROM staging.customers")
            .withRawSql("SELECT * FROM {{ ref('customers') }}");
    TableDataModel context = AIContextBuilder.toDataModelContext(dataModel);
    assertEquals("DBT", context.getModelType());
    assertEquals("models/marts/core/dim_customers.sql", context.getPath());
    assertEquals("banking_redshift", context.getSourceProject());
    assertEquals("SELECT * FROM staging.customers", context.getSql(), "compiled SQL must win");
  }

  @Test
  void toDataModelContext_fallsBackToRawSqlWhenCompiledAbsent() {
    DataModel dataModel =
        new DataModel()
            .withModelType(DataModel.ModelType.DBT)
            .withRawSql("SELECT * FROM {{ ref('customers') }}");
    assertEquals(
        "SELECT * FROM {{ ref('customers') }}",
        AIContextBuilder.toDataModelContext(dataModel).getSql());
  }

  @Test
  void toDataModelContext_nullWhenAbsentOrEmpty() {
    assertNull(AIContextBuilder.toDataModelContext(null));
    assertNull(AIContextBuilder.toDataModelContext(new DataModel()), "empty model must be dropped");
  }

  @Test
  void toDataModelContext_boundsOversizedSql() {
    DataModel dataModel =
        new DataModel().withModelType(DataModel.ModelType.DDL).withSql("SELECT 1 ".repeat(2000));
    String sql = AIContextBuilder.toDataModelContext(dataModel).getSql();
    assertTrue(
        sql.length() <= AIContextBuilder.MAX_DATA_MODEL_SQL_CHARS + 20,
        "model SQL must be bounded");
    assertTrue(sql.endsWith("(truncated)"), "bounded SQL must be marked truncated");
  }

  @Test
  void buildTableContext_includesDataModelWhenPresent() {
    Table table =
        new Table()
            .withName("orders")
            .withColumns(List.of())
            .withDataModel(
                new DataModel().withModelType(DataModel.ModelType.DBT).withSql("SELECT 1"));
    TableDataModel dataModel = AIContextBuilder.buildTableContext(table).getDataModel();
    assertEquals("DBT", dataModel.getModelType());
    assertEquals("SELECT 1", dataModel.getSql());
  }

  @Test
  void applySearchFields_materializesStructuralContextAndFkTargets() {
    Map<String, Object> doc = new HashMap<>();
    AIContextBuilder.applySearchFields(doc, sampleTable());
    assertTrue(doc.containsKey("aiContext"), "missing materialized aiContext");
    assertEquals(List.of(CUSTOMERS_ID_FQN), doc.get("aiContextForeignKeyTargets"));
    assertTrue(doc.get("aiContext") instanceof Map, "aiContext must be an object");
    assertTrue(
        ((Map<?, ?>) doc.get("aiContext")).containsKey("table"), "aiContext missing table context");
  }

  @Test
  void toDataQuality_mapsTestSummaryCounts() {
    DataQuality dq =
        AIContextBuilder.toDataQuality(
            new TestSummary().withTotal(5).withSuccess(3).withFailed(2).withAborted(0));
    assertEquals(5, dq.getTotal());
    assertEquals(3, dq.getPassed());
    assertEquals(2, dq.getFailed());
    assertEquals(0, dq.getAborted());
  }

  @Test
  void populateProfile_readsRowCountAndColumnShape() {
    Table profiled =
        new Table()
            .withProfile(new TableProfile().withRowCount(1000.0).withTimestamp(123L))
            .withColumns(
                List.of(
                    new Column()
                        .withName("status")
                        .withProfile(
                            new ColumnProfile()
                                .withNullProportion(0.1)
                                .withDistinctCount(3.0)
                                .withMin("A")
                                .withMax("Z"))));
    Observability observability = new Observability();
    AIContextBuilder.populateProfile(observability, profiled);
    assertEquals(1000.0, observability.getRowCount());
    assertEquals(123L, observability.getProfiledAt());
    assertEquals(1, observability.getColumnProfiles().size());
    assertEquals("status", observability.getColumnProfiles().get(0).getName());
    assertEquals(0.1, observability.getColumnProfiles().get(0).getNullProportion());
    assertEquals("Z", observability.getColumnProfiles().get(0).getMax());
  }

  @Test
  void populateProfile_carriesSampleMetadataAndDetailedColumnStats() {
    CardinalityDistribution distribution =
        new CardinalityDistribution()
            .withCategories(List.of("active", "Others"))
            .withCounts(List.of(80, 20))
            .withPercentages(List.of(80.0, 20.0));
    Table profiled =
        new Table()
            .withProfile(
                new TableProfile()
                    .withRowCount(1000.0)
                    .withTimestamp(123L)
                    .withProfileSample(50.0)
                    .withProfileSampleType(TableProfile.ProfileSampleType.PERCENTAGE))
            .withColumns(
                List.of(
                    new Column()
                        .withName("status")
                        .withProfile(
                            new ColumnProfile()
                                .withUniqueProportion(0.97)
                                .withMean(12.5)
                                .withMedian(11.0)
                                .withCardinalityDistribution(distribution))));
    Observability observability = new Observability();
    AIContextBuilder.populateProfile(observability, profiled);
    assertEquals(50.0, observability.getProfileSample());
    assertEquals("PERCENTAGE", observability.getProfileSampleType());
    ColumnProfileSummary summary = observability.getColumnProfiles().get(0);
    assertEquals(0.97, summary.getUniqueProportion());
    assertEquals(12.5, summary.getMean());
    assertEquals(11.0, summary.getMedian());
    assertEquals(distribution, summary.getCardinalityDistribution());
  }

  @Test
  void serviceRef_andServiceType_resolveFromTable() {
    EntityReference service =
        new EntityReference()
            .withId(UUID.fromString("33333333-3333-3333-3333-333333333333"))
            .withName("snowflake_prod")
            .withType("databaseService");
    Table table =
        sampleTable()
            .withService(service)
            .withServiceType(CreateDatabaseService.DatabaseServiceType.Snowflake);
    assertEquals(service, AIContextBuilder.serviceRef(table));
    assertEquals("Snowflake", AIContextBuilder.serviceType(table));
    assertNull(AIContextBuilder.serviceRef(new Metric()), "non-table assets carry no service ref");
    assertNull(AIContextBuilder.serviceType(new Metric()));
  }

  @Test
  void buildTableContext_composesAllStructuralSignals() {
    TableContext context = AIContextBuilder.buildTableContext(sampleTable());
    assertEquals(2, context.getColumns().size());
    assertEquals(List.of("id"), context.getPrimaryKey());
    assertEquals(1, context.getForeignKeys().size());
    assertEquals(1, context.getFrequentJoins().size());
    assertEquals(List.of("created_at"), context.getPartitionColumns());
  }

  @Test
  void boundedSampleData_keepsColumnsAndOnlyFirstTenRows() {
    List<List<Object>> rows = new ArrayList<>();
    for (int index = 0; index < 12; index++) {
      rows.add(new ArrayList<>(List.of(index, "value-" + index)));
    }
    TableData source = new TableData().withColumns(List.of("id", "value")).withRows(rows);

    TableData bounded = AIContextBuilder.boundedSampleData(source);

    assertEquals(List.of("id", "value"), bounded.getColumns());
    assertEquals(10, bounded.getRows().size());
    assertEquals(List.of(9, "value-9"), bounded.getRows().get(9));
    rows.get(0).set(1, "mutated");
    assertEquals("value-0", bounded.getRows().get(0).get(1));
  }

  @Test
  void fullContentOf_stripsImagesFromArticleAndKeepsMetricExpressionVerbatim() {
    String payload = "A".repeat(5_000);
    Page article =
        new Page()
            .withName("architecture")
            .withDescription(
                "<p class=\"om-p\">Overview: x &gt;&#61; 1 and &#39;a&#39;</p>"
                    + "<p><img src=\"data:image/png;base64,"
                    + payload
                    + "\"></p>"
                    + "<p>References <a data-entitytype=\"table\" data-fqn=\"svc.db.sch.orders\""
                    + " class=\"om-mention\">Orders</a>.</p>");

    String pageContent = AIContextBuilder.fullContentOf(article);

    assertFalse(pageContent.contains("base64"));
    assertFalse(pageContent.contains("<img"));
    assertFalse(pageContent.contains("class="));
    assertTrue(pageContent.contains("Overview: x >= 1 and 'a'"), pageContent);
    assertTrue(pageContent.contains("data-fqn=\"svc.db.sch.orders\""));

    Metric metric =
        new Metric()
            .withName("net_revenue")
            .withDescription(
                "<p>Net revenue</p><img src=\"data:image/png;base64," + payload + "\">")
            .withMetricExpression(
                new MetricExpression()
                    .withCode("SELECT SUM(amount) FROM orders WHERE amount > 0 AND amount < 1000"));

    String metricContent = AIContextBuilder.fullContentOf(metric);

    assertFalse(metricContent.contains("base64"));
    assertTrue(metricContent.contains("Net revenue"));
    assertTrue(
        metricContent.contains("SELECT SUM(amount) FROM orders WHERE amount > 0 AND amount < 1000"),
        "SQL comparison operators must not be HTML-escaped by PromptText");

    Metric imageOnlyMetric =
        new Metric()
            .withName("image_only")
            .withDescription("<img src=\"data:image/png;base64," + payload + "\">")
            .withMetricExpression(new MetricExpression().withCode("COUNT(*)"));
    assertEquals("COUNT(*)", AIContextBuilder.fullContentOf(imageOnlyMetric));

    ContextMemory memory =
        new ContextMemory()
            .withName("memo")
            .withAnswer(
                "<p>Keep active accounts.</p><img src=\"data:image/png;base64," + payload + "\">");
    String memoryContent = AIContextBuilder.fullContentOf(memory);
    assertFalse(memoryContent.contains("base64"));
    assertTrue(memoryContent.contains("Keep active accounts."));
  }
}
