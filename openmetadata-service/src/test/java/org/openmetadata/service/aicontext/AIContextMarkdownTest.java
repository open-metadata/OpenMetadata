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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.data.MetricDimension;
import org.openmetadata.schema.api.data.MetricExpression;
import org.openmetadata.schema.api.data.MetricMeasure;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.type.AIContext;
import org.openmetadata.schema.type.CardinalityDistribution;
import org.openmetadata.schema.type.ColumnLineage;
import org.openmetadata.schema.type.TableData;
import org.openmetadata.schema.type.aicontext.AssetContext;
import org.openmetadata.schema.type.aicontext.ColumnProfileSummary;
import org.openmetadata.schema.type.aicontext.ConceptBinding;
import org.openmetadata.schema.type.aicontext.ConceptContext;
import org.openmetadata.schema.type.aicontext.ConceptEvidence;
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
import org.openmetadata.schema.type.personaContext.ContextSection;

/**
 * Unit tests for {@link AIContextMarkdown}: verify the LLM-facing markdown carries the frontmatter,
 * the schema table, and the foreign-key / join cross-links an agent needs for SQL generation.
 */
class AIContextMarkdownTest {

  @Test
  void metricGenericSemanticsPreserveTheAcceptedConceptMarkdown() {
    final ConceptContext concept =
        new ConceptContext()
            .withDefinition("SUM(amount)")
            .withFilters(List.of("status = 'paid'", "amount > 0"))
            .withGranularity("MONTH")
            .withUnit("DOLLARS");
    final AIContext context =
        new AIContext()
            .withEntityType("metric")
            .withFullyQualifiedName("revenue")
            .withAssetContext(
                new AssetContext()
                    .withConceptContext(concept)
                    .withGeneric(new GenericAssetContext().withDefinition("SUM(amount)")));
    final String original = AIContextMarkdown.render(context);
    final Metric metric =
        new Metric()
            .withMetricExpression(new MetricExpression().withCode("SUM(amount)"))
            .withDimensions(List.of(new MetricDimension().withName("region")))
            .withMeasures(List.of(new MetricMeasure().withName("amount").withAggregation("sum")));
    context
        .getAssetContext()
        .withGeneric(AIContextBuilder.buildMetricContext(metric, concept, true, false));

    assertEquals(original, AIContextMarkdown.render(context));
    assertTrue(original.contains("(status = 'paid')\nAND (amount > 0)"));
    assertTrue(original.contains("MONTH"));
    assertTrue(original.contains("DOLLARS"));
    assertFalse(original.contains("Dimensions"));
    assertFalse(original.contains("Measures"));
  }

  @Test
  void renderPreservesColumnGlossaryDefinitionsOnTheirField() {
    AIContext context = sampleContext();
    context
        .getAssetContext()
        .getTable()
        .getColumns()
        .get(1)
        .withGlossaryTerms(
            List.of(
                new KnowledgeItem()
                    .withType(KnowledgeItem.Type.GLOSSARY_TERM)
                    .withFullyQualifiedName("Business.CustomerId")
                    .withContent("The customer identifier.")));

    String markdown = AIContextMarkdown.render(context);

    assertTrue(markdown.contains("Glossary Terms"));
    assertTrue(markdown.contains("Column customer_id"));
    assertTrue(markdown.contains("Business.CustomerId"));
    assertTrue(markdown.contains("The customer identifier."));
  }

  @Test
  void renderConceptIncludesBindingsProfilesEvidenceAndActualTruncationTotals() {
    ConceptContext concept =
        new ConceptContext()
            .withDefinition("SUM(amount_cents) / 100")
            .withBindings(
                List.of(
                    new ConceptBinding()
                        .withAssetFqn("svc.db.schema.orders")
                        .withAssetType("table")
                        .withColumn("svc.db.schema.orders.amount_cents")
                        .withDataType("BIGINT")
                        .withProfile(
                            new ColumnProfileSummary()
                                .withName("amount_cents")
                                .withDistinctCount(4.0))
                        .withSampleValues(List.of(100, 200))))
            .withTotalAssets(12)
            .withTotalBindings(30)
            .withTruncated(true)
            .withEvidence(
                List.of(
                    new ConceptEvidence()
                        .withFullyQualifiedName("saved.revenue")
                        .withQuery("SELECT SUM(amount_cents) / 100 FROM orders")));
    AIContext context =
        new AIContext()
            .withEntityType("metric")
            .withFullyQualifiedName("Revenue")
            .withAssetContext(new AssetContext().withConceptContext(concept));

    String markdown = AIContextMarkdown.render(context);

    assertTrue(markdown.contains("SUM(amount_cents) / 100"));
    assertTrue(markdown.contains("svc.db.schema.orders.amount_cents"));
    assertTrue(markdown.contains("BIGINT"));
    assertTrue(markdown.contains("1 of 30 counted bindings"));
    assertTrue(markdown.contains("counting stops after 500 candidate assets"));
    assertTrue(markdown.contains("12 visible assets"));
    assertTrue(markdown.contains("Distinct"));
    assertTrue(markdown.contains("100, 200"));
    assertTrue(markdown.contains("saved.revenue"));
    assertTrue(markdown.contains("SELECT SUM(amount_cents) / 100 FROM orders"));
  }

  private AIContext sampleContext() {
    TableContext table =
        new TableContext()
            .withColumns(
                List.of(
                    new FieldContext()
                        .withName("id")
                        .withDataType("BIGINT")
                        .withConstraint("PRIMARY_KEY"),
                    new FieldContext().withName("customer_id").withDataType("bigint")))
            .withPrimaryKey(List.of("id"))
            .withForeignKeys(
                List.of(
                    new ForeignKey()
                        .withColumns(List.of("customer_id"))
                        .withReferredColumns(List.of("svc.db.sch.customers.id"))
                        .withRelationshipType("MANY_TO_ONE")))
            .withFrequentJoins(
                List.of(
                    new JoinHint()
                        .withColumn("customer_id")
                        .withJoinedWith("svc.db.sch.customers.id")
                        .withJoinCount(128)))
            .withPartitionColumns(List.of("created_at"));
    return new AIContext()
        .withEntityType("table")
        .withDisplayName("Orders")
        .withFullyQualifiedName("svc.db.sch.orders")
        .withDescription("Orders placed by customers.")
        .withTags(List.of("Tier.Tier1", "PII.None"))
        .withGeneratedAt(1782864000000L)
        .withUpstream(List.of("svc.db.sch.raw_orders"))
        .withGlossaryTerms(
            List.of(
                new KnowledgeItem()
                    .withType(KnowledgeItem.Type.GLOSSARY_TERM)
                    .withName("Order")
                    .withDisplayName("Order")
                    .withFullyQualifiedName("Business.Order")
                    .withContent("An order placed by a customer.")))
        .withAssetContext(new AssetContext().withTable(table));
  }

  @Test
  void render_emitsFrontmatterWithTypeTitleAndTags() {
    String markdown = render();
    assertTrue(markdown.startsWith("---\n"), "missing opening frontmatter");
    assertTrue(markdown.contains("type: \"table\""), "missing type");
    assertTrue(markdown.contains("title: \"Orders\""), "missing title");
    assertTrue(
        markdown.contains("description: \"Orders placed by customers.\""),
        "missing one-line description summary");
    assertTrue(markdown.contains("tags: [\"Tier.Tier1\", \"PII.None\"]"), "missing tags");
    assertTrue(markdown.contains("timestamp: \"2026-07-01T"), "missing ISO timestamp");
  }

  @Test
  void textMarkdownMediaType_declaresUtf8Charset() {
    assertTrue(
        AIContextMarkdown.TEXT_MARKDOWN.contains("charset=UTF-8"),
        "markdown media type must declare UTF-8 or clients default text/* to ISO-8859-1 and "
            + "mojibake the em dashes, arrows and section signs the document embeds");
  }

  @Test
  void render_emitsDataModelSectionWithFencedSql() {
    TableContext table =
        new TableContext()
            .withColumns(List.of(new FieldContext().withName("id").withDataType("BIGINT")))
            .withDataModel(
                new TableDataModel()
                    .withModelType("DBT")
                    .withPath("models/marts/core/dim_customers.sql")
                    .withSourceProject("banking_redshift")
                    .withSql("SELECT * FROM staging.customers"));
    AIContext context =
        new AIContext()
            .withEntityType("table")
            .withFullyQualifiedName("svc.db.sch.orders")
            .withAssetContext(new AssetContext().withTable(table));
    String markdown = AIContextMarkdown.render(context);
    assertTrue(markdown.contains("# Data Model"), "missing Data Model heading");
    assertTrue(markdown.contains("**Type:** `DBT`"), "missing model type");
    assertTrue(
        markdown.contains("**Path:** `models/marts/core/dim_customers.sql`"), "missing model path");
    assertTrue(markdown.contains("**Project:** `banking_redshift`"), "missing source project");
    assertTrue(
        markdown.contains("```sql\nSELECT * FROM staging.customers\n```"),
        "missing fenced SQL block");
  }

  @Test
  void render_emitsResourceUriWhenPresent() {
    AIContext context =
        new AIContext()
            .withEntityType("table")
            .withFullyQualifiedName("svc.db.sch.orders")
            .withResource(java.net.URI.create("https://openmetadata.example/api/v1/tables/abc"));
    String markdown = AIContextMarkdown.render(context);
    assertTrue(
        markdown.contains("resource: \"https://openmetadata.example/api/v1/tables/abc\""),
        "missing canonical resource URI");
  }

  @Test
  void render_quotesYamlSignificantCharactersInFrontmatter() {
    AIContext context =
        new AIContext()
            .withEntityType("table")
            .withDisplayName("Orders: \"gold\" tier\nrevenue")
            .withFullyQualifiedName("svc.db.sch.orders");
    String markdown = AIContextMarkdown.render(context);
    assertTrue(
        markdown.contains("title: \"Orders: \\\"gold\\\" tier revenue\""),
        "frontmatter must quote and escape YAML-significant characters");
  }

  @Test
  void render_emitsSchemaTableWithColumns() {
    String markdown = render();
    assertTrue(markdown.contains("# Schema"), "missing schema heading");
    assertTrue(markdown.contains("| id | BIGINT | PRIMARY_KEY |"), "missing id column row");
    assertTrue(
        markdown.contains("| customer_id | bigint | -- |  |"),
        "missing constraint must render as --");
    assertTrue(markdown.contains("**Primary key:** id"), "missing primary key line");
    assertTrue(markdown.contains("**Partitioned by:** created_at"), "missing partition line");
  }

  @Test
  void render_keepsExplicitNullConstraintVerbatim() {
    AIContext context =
        new AIContext()
            .withEntityType("table")
            .withFullyQualifiedName("svc.db.sch.orders")
            .withAssetContext(
                new AssetContext()
                    .withTable(
                        new TableContext()
                            .withColumns(
                                List.of(
                                    new FieldContext()
                                        .withName("nullable_value")
                                        .withDataType("string")
                                        .withConstraint("NULL")))));

    String markdown = AIContextMarkdown.render(context);

    assertTrue(markdown.contains("| nullable_value | string | NULL |  |"));
    assertFalse(markdown.contains("| nullable_value | string | -- |  |"));
  }

  @Test
  void render_emitsForeignKeyAndJoinCrossLinks() {
    String markdown = render();
    assertTrue(markdown.contains("# Foreign Keys"), "missing foreign key heading");
    assertTrue(
        markdown.contains("`customer_id` → `svc.db.sch.customers.id` (MANY_TO_ONE)"),
        "missing foreign key cross-link");
    assertTrue(markdown.contains("# Frequent Joins"), "missing joins heading");
    assertTrue(
        markdown.contains("`customer_id` ↔ `svc.db.sch.customers.id` (128×)"),
        "missing join cross-link");
  }

  @Test
  void render_keepsTheTextOfAnArticleAsItWasRead() {
    String article = ":::rule{level=\"never\"}\nSELECT 1 WHERE a <b.x AND c> 0\n:::";
    AIContext context =
        new AIContext()
            .withEntityType("table")
            .withFullyQualifiedName("svc.db.sch.orders")
            .withArticles(
                List.of(
                    new KnowledgeItem()
                        .withType(KnowledgeItem.Type.PAGE)
                        .withName("Revenue Rules")
                        .withFullyQualifiedName("kb.revenue_rules")
                        .withContent(article)));

    String markdown = AIContextMarkdown.render(context);

    assertTrue(markdown.contains("SELECT 1 WHERE a <b.x AND c> 0"), markdown);
    assertTrue(markdown.contains(":::rule{level=\"never\"}"), markdown);
  }

  @Test
  void render_marksTruncatedKnowledgeWithFetchHint() {
    AIContext context =
        new AIContext()
            .withEntityType("table")
            .withFullyQualifiedName("svc.db.sch.orders")
            .withArticles(
                List.of(
                    new KnowledgeItem()
                        .withType(KnowledgeItem.Type.PAGE)
                        .withName("Revenue Rules")
                        .withFullyQualifiedName("kb.revenue_rules")
                        .withContent("Exclude refunded orders.")
                        .withContentTruncated(true)));
    String markdown = AIContextMarkdown.render(context);
    assertTrue(markdown.contains("Exclude refunded orders."), "excerpt body should render");
    assertTrue(
        markdown.contains(
            "get_entity_details(entityType=`page`, fqn=`kb.revenue_rules`, include=[\"content\"])"),
        "truncated item must carry the retrieval hint for get_entity_details");
    assertFalse(
        markdown.contains("get_knowledge_content"),
        "truncated item must not reference the removed get_knowledge_content tool");
  }

  @Test
  void render_emitsBusinessDefinitionsAndLineage() {
    String markdown = render();
    assertTrue(markdown.contains("# Business Definitions"), "missing business definitions heading");
    assertTrue(markdown.contains("### Order"), "missing glossary term label");
    assertTrue(markdown.contains("`Business.Order`"), "missing glossary term fqn");
    assertTrue(markdown.contains("An order placed by a customer."), "missing glossary definition");
    assertTrue(markdown.contains("# Lineage"), "missing lineage heading");
    assertTrue(markdown.contains("**Upstream:** `svc.db.sch.raw_orders`"), "missing upstream");
  }

  @Test
  void render_emitsNestedUpstreamColumnLineage() {
    String upstreamFqn = "svc.db.raw.orders";
    AIContext context =
        new AIContext()
            .withEntityType("table")
            .withFullyQualifiedName("svc.db.sch.orders")
            .withUpstream(List.of(upstreamFqn))
            .withDownstream(List.of("svc.db.analytics.orders"))
            .withUpstreamEdges(
                List.of(
                    new LineageEdgeContext()
                        .withFullyQualifiedName(upstreamFqn)
                        .withColumns(
                            List.of(
                                new ColumnLineage()
                                    .withFromColumns(List.of(upstreamFqn + ".account_id"))
                                    .withToColumn("svc.db.sch.orders.account_id"),
                                new ColumnLineage()
                                    .withFromColumns(
                                        List.of(upstreamFqn + ".balance", upstreamFqn + ".fee"))
                                    .withToColumn("svc.db.sch.orders.amount")
                                    .withFunction("SUM")))));

    String markdown = AIContextMarkdown.render(context);

    assertTrue(
        markdown.contains(
            "**Upstream:**\n"
                + "- `svc.db.raw.orders`\n"
                + "  - `account_id → account_id`\n"
                + "  - `balance, fee → amount (SUM)`\n\n"
                + "**Downstream:** `svc.db.analytics.orders`"));
  }

  @Test
  void render_preservesFlatLineageWhenEdgesHaveNoColumnMappings() {
    AIContext context =
        new AIContext()
            .withEntityType("table")
            .withFullyQualifiedName("svc.db.sch.orders")
            .withUpstream(List.of("svc.db.raw.orders"))
            .withUpstreamEdges(
                List.of(
                    new LineageEdgeContext()
                        .withFullyQualifiedName("svc.db.raw.orders")
                        .withColumns(null)));

    String markdown = AIContextMarkdown.render(context);

    assertTrue(markdown.contains("**Upstream:** `svc.db.raw.orders`\n"));
    assertFalse(markdown.contains("**Upstream:**\n- `svc.db.raw.orders`"));
  }

  @Test
  void render_flipsPrefixesForDownstreamColumnLineage() {
    String downstreamFqn = "svc.db.analytics.enriched_orders";
    AIContext context =
        new AIContext()
            .withEntityType("table")
            .withFullyQualifiedName("svc.db.sch.orders")
            .withDownstream(List.of(downstreamFqn))
            .withDownstreamEdges(
                List.of(
                    new LineageEdgeContext()
                        .withFullyQualifiedName(downstreamFqn)
                        .withColumns(
                            List.of(
                                new ColumnLineage()
                                    .withFromColumns(List.of("svc.db.sch.orders.gross"))
                                    .withToColumn(downstreamFqn + ".net")))));

    String markdown = AIContextMarkdown.render(context);

    assertTrue(
        markdown.contains(
            "**Downstream:**\n"
                + "- `svc.db.analytics.enriched_orders`\n"
                + "  - `gross → net`\n"));
  }

  @Test
  void shortName_stripsOnlyAnExactEntityPrefix() {
    assertEquals(
        "amount", AIContextMarkdown.shortName("svc.db.sch.orders.amount", "svc.db.sch.orders"));
    assertEquals(
        "other.db.sch.orders.amount",
        AIContextMarkdown.shortName("other.db.sch.orders.amount", "svc.db.sch.orders"));
    assertEquals(
        "svc.db.sch.ordersX.amount",
        AIContextMarkdown.shortName("svc.db.sch.ordersX.amount", "svc.db.sch.orders"));
    assertEquals(
        "svc.db.sch.orders.amount", AIContextMarkdown.shortName("svc.db.sch.orders.amount", null));
  }

  @Test
  void render_doesNotNoteUntruncatedColumnMappingsAtTheCap() {
    List<ColumnLineage> mappings = new ArrayList<>();
    for (int index = 0; index < AIContextBuilder.MAX_COLUMN_MAPPINGS_PER_EDGE; index++) {
      mappings.add(
          new ColumnLineage()
              .withFromColumns(List.of("svc.db.raw.orders.source_" + index))
              .withToColumn("svc.db.sch.orders.target_" + index));
    }
    AIContext context =
        new AIContext()
            .withEntityType("table")
            .withFullyQualifiedName("svc.db.sch.orders")
            .withUpstream(List.of("svc.db.raw.orders"))
            .withDownstream(List.of("svc.db.analytics.orders"))
            .withUpstreamEdges(
                List.of(
                    new LineageEdgeContext()
                        .withFullyQualifiedName("svc.db.raw.orders")
                        .withColumns(mappings)));

    String markdown = AIContextMarkdown.render(context);

    assertFalse(
        markdown.contains(
            "_Column mappings are capped at 25 per edge — fetch the full lineage graph with "
                + "get_entity_lineage(entityType=`table`, fqn=`svc.db.sch.orders`)._"));
  }

  @Test
  void render_notesOnlyWhenColumnMappingsWereTruncated() {
    AIContext context =
        new AIContext()
            .withEntityType("table")
            .withFullyQualifiedName("svc.db.sch.orders")
            .withDownstream(List.of("svc.db.analytics.orders"))
            .withUpstreamEdges(
                List.of(
                    new LineageEdgeContext()
                        .withFullyQualifiedName("svc.db.raw.orders")
                        .withColumns(
                            List.of(
                                new ColumnLineage()
                                    .withFromColumns(List.of("svc.db.raw.orders.source"))
                                    .withToColumn("svc.db.sch.orders.target")))
                        .withColumnsTruncated(true)));

    String markdown = AIContextMarkdown.render(context);

    assertTrue(
        markdown.contains(
            "_Column mappings are capped at 25 per edge — fetch the full lineage graph with "
                + "get_entity_lineage(entityType=`table`, fqn=`svc.db.sch.orders`)._"));
    assertTrue(
        markdown.contains(
            "**Downstream:** `svc.db.analytics.orders`\n\n_Column mappings are capped"));
  }

  @Test
  void render_sanitizesDelimiterSensitiveLineageValues() {
    String upstreamFqn = "svc.db.raw.or`ders\nv2";
    AIContext context =
        new AIContext()
            .withEntityType("table")
            .withFullyQualifiedName("svc.db.sch.orders")
            .withUpstream(List.of(upstreamFqn))
            .withUpstreamEdges(
                List.of(
                    new LineageEdgeContext()
                        .withFullyQualifiedName(upstreamFqn)
                        .withColumns(
                            List.of(
                                new ColumnLineage()
                                    .withFromColumns(List.of(upstreamFqn + ".source`_amount\nraw"))
                                    .withToColumn("svc.db.sch.orders.target`_amount\r\nnet")
                                    .withFunction("coalesce(`amount`,\n0)")))));

    String markdown = AIContextMarkdown.render(context);

    assertTrue(
        markdown.contains(
            "- `svc.db.raw.orders v2`\n"
                + "  - `source_amount raw → target_amount net (coalesce(amount, 0))`\n"));
    assertFalse(markdown.contains("or`ders"));
  }

  @Test
  void render_skipsBlankTargetsAndRendersMappingsWithoutSources() {
    AIContext context =
        new AIContext()
            .withEntityType("table")
            .withFullyQualifiedName("svc.db.sch.orders")
            .withUpstream(List.of("svc.db.raw.orders"))
            .withUpstreamEdges(
                List.of(
                    new LineageEdgeContext()
                        .withFullyQualifiedName("svc.db.raw.orders")
                        .withColumns(
                            List.of(
                                new ColumnLineage()
                                    .withFromColumns(List.of("svc.db.raw.orders.ignored"))
                                    .withToColumn(" "),
                                new ColumnLineage()
                                    .withFromColumns(List.of())
                                    .withToColumn("svc.db.sch.orders.x"),
                                new ColumnLineage()
                                    .withFromColumns(
                                        Arrays.asList(
                                            "svc.db.raw.orders.a",
                                            null,
                                            "",
                                            " ",
                                            "svc.db.raw.orders.b"))
                                    .withToColumn("svc.db.sch.orders.y")))));

    String markdown = AIContextMarkdown.render(context);

    assertTrue(markdown.contains("  - `→ x`\n"));
    assertTrue(markdown.contains("  - `a, b → y`\n"));
    assertFalse(markdown.contains("ignored"));
    assertFalse(markdown.contains("a, , b"));
  }

  @Test
  void render_emitsObservabilityProfileAndDataQuality() {
    AIContext context =
        new AIContext()
            .withEntityType("table")
            .withFullyQualifiedName("svc.db.sch.orders")
            .withObservability(
                new Observability()
                    .withRowCount(1000.0)
                    .withColumnProfiles(
                        List.of(
                            new ColumnProfileSummary()
                                .withName("status")
                                .withNullProportion(0.1)
                                .withDistinctCount(3.0)
                                .withMin("A")
                                .withMax("Z")))
                    .withDataQuality(
                        new DataQuality().withTotal(5).withPassed(3).withFailed(2).withAborted(0)));
    String markdown = AIContextMarkdown.render(context);
    assertTrue(markdown.contains("# Data Profile"), "missing profile heading");
    assertTrue(markdown.contains("**Row count:** 1000"), "missing row count");
    assertTrue(markdown.contains("| status | 10% | 3 | A | Z |"), "missing column profile row");
    assertTrue(markdown.contains("# Data Quality"), "missing data quality heading");
    assertTrue(markdown.contains("failed: 2"), "missing failed count");
    assertTrue(markdown.contains("currently failing"), "missing failing-test warning");
  }

  private static String qualityMarkdown(DataQuality dataQuality) {
    return AIContextMarkdown.render(
        new AIContext()
            .withEntityType("table")
            .withFullyQualifiedName("svc.db.sch.orders")
            .withObservability(new Observability().withDataQuality(dataQuality)));
  }

  @Test
  void render_saysQualityIsUnmeasuredWhenNoTestIsDefined() {
    // An attached suite with no test cases in it is a normal state - the suite is created before
    // its tests - and gating only on passed+failed+aborted told the reader every one of those
    // assets had tests that never ran, which is a state that does not exist.
    String markdown =
        qualityMarkdown(new DataQuality().withTotal(0).withPassed(0).withFailed(0).withAborted(0));

    assertTrue(markdown.contains("No data-quality test is defined"), "missing unmeasured verdict");
    assertFalse(
        markdown.contains("has ever executed"),
        "an asset with no tests must not be described as having tests that never ran");
  }

  @Test
  void render_saysTestsAreUnverifiedWhenDefinedButNeverRun() {
    String markdown =
        qualityMarkdown(new DataQuality().withTotal(13).withPassed(0).withFailed(0).withAborted(0));

    assertTrue(markdown.contains("None of the 13"), "the count of defined tests is load-bearing");
    assertTrue(markdown.contains("NOT the same as"), "zero failures must not read as healthy");
  }

  @Test
  void render_addsNoCoverageVerdictWhenTestsHaveRun() {
    String markdown =
        qualityMarkdown(new DataQuality().withTotal(4).withPassed(4).withFailed(0).withAborted(0));

    assertFalse(markdown.contains("No data-quality test is defined"), "tests exist");
    assertFalse(markdown.contains("None of the"), "and they ran");
  }

  @Test
  void appendEntitySections_honorsSelectionAndHeadingDepth() {
    StringBuilder markdown = new StringBuilder();
    AIContextMarkdown.appendEntitySections(
        markdown,
        sampleContext(),
        Set.of(ContextSection.DESCRIPTION, ContextSection.SCHEMA),
        "###");

    assertTrue(markdown.toString().contains("### Schema"));
    assertTrue(markdown.toString().contains("Orders placed by customers."));
    assertFalse(markdown.toString().contains("Foreign Keys"));
  }

  @Test
  void render_preservesMetricSqlInGenericAndConceptContext() {
    String sql = "SELECT SUM(CASE WHEN amount <b AND b> 0 THEN amount ELSE 0 END) FROM events";
    AIContext context =
        new AIContext()
            .withEntityType("metric")
            .withFullyQualifiedName("MonthlyActiveUsers")
            .withAssetContext(
                new AssetContext().withGeneric(new GenericAssetContext().withDefinition(sql)));

    String markdown = AIContextMarkdown.render(context);

    assertTrue(markdown.contains("# Definition"), "missing Definition heading");
    assertTrue(markdown.contains("```sql\n" + sql + "\n```"), "missing metric expression block");

    context.getAssetContext().withConceptContext(new ConceptContext().withDefinition(sql));
    markdown = AIContextMarkdown.render(context);

    assertTrue(markdown.contains("# Concept Definition"));
    assertTrue(markdown.contains("```sql\n" + sql + "\n```"), "metric SQL must stay verbatim");
  }

  @Test
  void render_emitsSampleDataRowsUnderSchema() {
    AIContext context = sampleContext();
    context
        .getAssetContext()
        .getTable()
        .withSampleData(
            new TableData()
                .withColumns(List.of("id", "customer_id"))
                .withRows(List.of(List.of(1, 42), List.of(2, 43))));

    String markdown = AIContextMarkdown.render(context);

    assertTrue(markdown.contains("# Sample Data"), "missing sample-data heading");
    assertTrue(
        markdown.contains("not the full table"),
        "sample rows must be captioned as a sample so the agent does not read them as the table");
    assertTrue(markdown.contains("| id | customer_id |"), "missing sample-data header row");
    assertTrue(markdown.contains("| 1 | 42 |"), "missing first sample row");
    assertTrue(markdown.contains("| 2 | 43 |"), "missing second sample row");
  }

  @Test
  void render_omitsSampleDataWhenAbsentOrEmpty() {
    assertFalse(render().contains("Sample Data"), "no sample data attached");

    AIContext context = sampleContext();
    context
        .getAssetContext()
        .getTable()
        .withSampleData(new TableData().withColumns(List.of("id")).withRows(List.of()));

    assertFalse(
        AIContextMarkdown.render(context).contains("Sample Data"),
        "a column-only payload carries no values to show");
  }

  @Test
  void render_sanitizesAndPadsDelimiterSensitiveSampleValues() {
    AIContext context = sampleContext();
    context
        .getAssetContext()
        .getTable()
        .withSampleData(
            new TableData()
                .withColumns(List.of("a", "b", "c"))
                .withRows(List.of(Arrays.asList("x|y", "line1\nline2", null))));

    String markdown = AIContextMarkdown.render(context);

    assertTrue(
        markdown.contains("| x\\|y | line1 line2 |  |"),
        "pipes must be escaped, newlines flattened, and a null value rendered as an empty cell");
  }

  @Test
  void render_padsRaggedSampleRowsToTheColumnWidth() {
    AIContext context = sampleContext();
    context
        .getAssetContext()
        .getTable()
        .withSampleData(
            new TableData()
                .withColumns(List.of("a", "b", "c"))
                .withRows(List.of(List.of("only"), List.of("x", "y", "z", "overflow"))));

    String markdown = AIContextMarkdown.render(context);

    assertTrue(
        markdown.contains("| only |  |  |"), "a short row must be padded, not left misaligned");
    assertTrue(
        markdown.contains("| x | y | z |"),
        "values beyond the declared columns must be dropped, not appended as phantom cells");
    assertFalse(markdown.contains("overflow"), "overflowing cell must not widen the table");
  }

  @Test
  void render_capsLongSampleValues() {
    AIContext context = sampleContext();
    context
        .getAssetContext()
        .getTable()
        .withSampleData(
            new TableData()
                .withColumns(List.of("blob"))
                .withRows(List.of(List.of("z".repeat(500)))));

    String markdown = AIContextMarkdown.render(context);

    assertFalse(markdown.contains("z".repeat(200)), "a blob column must not crowd out the context");
    assertTrue(markdown.contains("\u2026 |"), "a capped value must be marked as elided");
  }

  @Test
  void render_emitsLowCardinalityValuesInDataProfile() {
    final AIContext context =
        sampleContext()
            .withObservability(
                new Observability()
                    .withRowCount(500.0)
                    .withColumnProfiles(
                        List.of(
                            new ColumnProfileSummary()
                                .withName("status")
                                .withNullProportion(0.0)
                                .withDistinctCount(3.0)
                                .withCardinalityDistribution(
                                    new CardinalityDistribution()
                                        .withCategories(
                                            List.of("Active", "Closed", "Pending", "Others"))),
                            new ColumnProfileSummary()
                                .withName("category")
                                .withNullProportion(0.0)
                                .withDistinctCount(2.0)
                                .withCardinalityDistribution(
                                    new CardinalityDistribution()
                                        .withCategories(List.of("Active", "Others"))),
                            new ColumnProfileSummary()
                                .withName("user_id")
                                .withNullProportion(0.0)
                                .withDistinctCount(500.0)
                                .withCardinalityDistribution(
                                    new CardinalityDistribution()
                                        .withCategories(List.of("U1", "U2"))))));

    final String markdown = AIContextMarkdown.render(context);

    assertTrue(
        markdown.contains("| Column | Null % | Distinct | Min | Max | Values |"),
        "Data Profile should include Values column when low-cardinality enums exist");
    assertTrue(
        markdown.contains("| status | 0% | 3 |  |  | `Active`, `Closed`, `Pending` |"),
        "Synthetic Others bucket must be omitted when categories count disagrees with distinctCount");
    assertTrue(
        markdown.contains("| category | 0% | 2 |  |  | `Active`, `Others` |"),
        "Real Others category must be preserved when categories match distinctCount");
    assertFalse(
        markdown.contains("`U1`"), "High-cardinality columns (>15 distinct) must omit enum values");
  }

  @Test
  void render_truncatesEnumValuesAtWholeValueBoundariesAndPreservesLiteralChars() {
    final String longCategory = "category_value_".repeat(3);
    final AIContext context =
        sampleContext()
            .withObservability(
                new Observability()
                    .withRowCount(100.0)
                    .withColumnProfiles(
                        List.of(
                            new ColumnProfileSummary()
                                .withName("long_enum")
                                .withDistinctCount(5.0)
                                .withCardinalityDistribution(
                                    new CardinalityDistribution()
                                        .withCategories(
                                            List.of(
                                                longCategory + "1",
                                                longCategory + "2",
                                                longCategory + "3",
                                                longCategory + "4",
                                                longCategory + "5"))),
                            new ColumnProfileSummary()
                                .withName("special_enum")
                                .withDistinctCount(2.0)
                                .withCardinalityDistribution(
                                    new CardinalityDistribution()
                                        .withCategories(List.of("foo`bar", " padded "))),
                            new ColumnProfileSummary()
                                .withName("empty_enum")
                                .withDistinctCount(2.0)
                                .withCardinalityDistribution(
                                    new CardinalityDistribution()
                                        .withCategories(Arrays.asList("", "Active", null))))));

    final String markdown = AIContextMarkdown.render(context);

    assertTrue(
        markdown.contains(
            "`" + longCategory + "1`, `" + longCategory + "2`, `" + longCategory + "3`, \u2026 |"),
        "Enum values must truncate at whole value boundaries with ellipsis outside backticks");
    assertFalse(
        markdown.contains(longCategory + "4"),
        "Value exceeding character budget must be elided completely rather than sliced mid-span");
    assertTrue(
        markdown.contains("``foo`bar``, `  padded  `"),
        "Backticks and surrounding spaces in observed categories must be preserved verbatim");
    assertTrue(
        markdown.contains("| empty_enum |  | 2 |  |  | \"\", `Active` |"),
        "Empty string category must be preserved explicitly while null categories are skipped");
  }

  @Test
  void render_infersForeignKeyCardinalityOnlyWhenUndeclared() {
    final AIContext context = sampleContext();
    context
        .getAssetContext()
        .getTable()
        .withPrimaryKey(List.of("id"))
        .withColumns(
            List.of(
                new FieldContext().withName("id").withConstraint("PRIMARY_KEY"),
                new FieldContext().withName("badge_id").withConstraint("UNIQUE"),
                new FieldContext().withName("external_id").withConstraint("NOT_NULL_UNIQUE"),
                new FieldContext().withName("profile_id"),
                new FieldContext().withName("near_unique_id"),
                new FieldContext().withName("customer_id")))
        .withForeignKeys(
            List.of(
                new ForeignKey()
                    .withColumns(List.of("badge_id"))
                    .withReferredColumns(List.of("svc.db.sch.badges.id")),
                new ForeignKey()
                    .withColumns(List.of("external_id"))
                    .withReferredColumns(List.of("svc.db.sch.external.id")),
                new ForeignKey()
                    .withColumns(List.of("profile_id"))
                    .withReferredColumns(List.of("svc.db.sch.profiles.id")),
                new ForeignKey()
                    .withColumns(List.of("near_unique_id"))
                    .withReferredColumns(List.of("svc.db.sch.items.id")),
                new ForeignKey()
                    .withColumns(List.of("customer_id"))
                    .withReferredColumns(List.of("svc.db.sch.customers.id"))
                    .withRelationshipType("MANY_TO_ONE")));
    context.withObservability(
        new Observability()
            .withProfileSample(null)
            .withProfileSampleType("PERCENTAGE")
            .withColumnProfiles(
                List.of(
                    new ColumnProfileSummary().withName("profile_id").withUniqueProportion(1.0),
                    new ColumnProfileSummary()
                        .withName("near_unique_id")
                        .withUniqueProportion(0.9995))));

    final String fullProfileMd = AIContextMarkdown.render(context);
    assertTrue(fullProfileMd.contains("`badge_id` → `svc.db.sch.badges.id` [1:1]"));
    assertTrue(fullProfileMd.contains("`external_id` → `svc.db.sch.external.id` [1:1]"));
    assertTrue(
        fullProfileMd.contains(
            "`profile_id` → `svc.db.sch.profiles.id` [1:1 observed in profile]"));
    assertTrue(fullProfileMd.contains("`near_unique_id` → `svc.db.sch.items.id` [N:1]"));
    assertTrue(fullProfileMd.contains("`customer_id` → `svc.db.sch.customers.id` (MANY_TO_ONE)"));

    // Sampled profile at 1.0 must degrade to [N:1], while UNIQUE constraints stay [1:1].
    context.getObservability().withProfileSample(50.0);
    final String sampledProfileMd = AIContextMarkdown.render(context);
    assertTrue(sampledProfileMd.contains("`badge_id` → `svc.db.sch.badges.id` [1:1]"));
    assertTrue(sampledProfileMd.contains("`external_id` → `svc.db.sch.external.id` [1:1]"));
    assertTrue(sampledProfileMd.contains("`profile_id` → `svc.db.sch.profiles.id` [N:1]"));
  }

  @Test
  void render_doesNotMergeCaseDistinctQuotedColumnsForFkOrJsonKeys() {
    final AIContext context = sampleContext();
    context
        .getAssetContext()
        .getTable()
        .withPrimaryKey(List.of("ID"))
        .withColumns(
            List.of(
                new FieldContext().withName("ID").withConstraint("UNIQUE"),
                new FieldContext().withName("id"),
                new FieldContext().withName("meta").withDataType("jsonb").withDataTypeEnum("JSON"),
                new FieldContext().withName("META").withDataType("jsonb").withDataTypeEnum("JSON")))
        .withForeignKeys(
            List.of(
                new ForeignKey()
                    .withColumns(List.of("id"))
                    .withReferredColumns(List.of("svc.db.sch.other.id")),
                new ForeignKey()
                    .withColumns(List.of("ID"))
                    .withReferredColumns(List.of("svc.db.sch.other.ID"))))
        .withSampleData(
            new TableData()
                .withColumns(List.of("meta", "META"))
                .withRows(List.of(List.of("{\"lower_key\": 1}", "{\"upper_key\": 2}"))));
    context.withObservability(
        new Observability()
            .withProfileSample(null)
            .withProfileSampleType("PERCENTAGE")
            .withColumnProfiles(
                List.of(
                    new ColumnProfileSummary().withName("ID").withUniqueProportion(1.0),
                    new ColumnProfileSummary().withName("id").withUniqueProportion(0.2))));

    final String markdown = AIContextMarkdown.render(context);

    assertTrue(
        markdown.contains("`id` → `svc.db.sch.other.id` [N:1]"),
        "Lowercase id must not inherit UNIQUE/PK/profile evidence from uppercase ID");
    assertTrue(
        markdown.contains("`ID` → `svc.db.sch.other.ID` [1:1]"),
        "Exact match on uppercase ID must still resolve as [1:1]");
    assertTrue(markdown.contains("- `meta`: `lower_key`"));
    assertTrue(markdown.contains("- `META`: `upper_key`"));
  }

  @Test
  void render_extractsObservedJsonKeysInSampleDataAndCapsTotalLength() {
    final String veryLongKey = "k".repeat(350);
    final AIContext context = sampleContext();
    context
        .getAssetContext()
        .getTable()
        .withColumns(
            List.of(
                new FieldContext()
                    .withName("metrics_json")
                    .withDataType("jsonb")
                    .withDataTypeEnum("JSON"),
                new FieldContext()
                    .withName("wide_json")
                    .withDataType("jsonb")
                    .withDataTypeEnum("JSON"),
                new FieldContext().withName("name").withDataType("varchar")))
        .withSampleData(
            new TableData()
                .withColumns(List.of("metrics_json", "wide_json", "name"))
                .withRows(
                    List.of(
                        List.of(
                            "{\"techmeter\": 0.8, \"nested\": {\"whalemotion\": 1}}",
                            "{\"short_key\": 1, \"" + veryLongKey + "\": 2}",
                            "alpha"),
                        List.of(Map.of("makermotion", 0.4), "{not-valid-json", "beta"))));

    final String markdown = AIContextMarkdown.render(context);

    assertTrue(markdown.contains("**Observed JSON keys (non-exhaustive):**"));
    assertTrue(
        markdown.contains(
            "- `metrics_json`: `techmeter`, `nested`, `nested.whalemotion`, `makermotion`"));
    assertTrue(
        markdown.contains("- `wide_json`: `short_key`, \u2026"),
        "JSON keys summary must cap total character length at whole-key boundaries");
    assertFalse(
        markdown.contains(veryLongKey),
        "Over-budget JSON key must be omitted rather than crowding out the markdown context");
  }

  private String render() {
    return AIContextMarkdown.render(sampleContext());
  }
}
