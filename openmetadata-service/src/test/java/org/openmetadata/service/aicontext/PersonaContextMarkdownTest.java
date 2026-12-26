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
package org.openmetadata.service.aicontext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.api.data.MetricExpression;
import org.openmetadata.schema.entity.data.Metric;
import org.openmetadata.schema.entity.data.Page;
import org.openmetadata.schema.entity.teams.Persona;
import org.openmetadata.schema.type.AIContext;
import org.openmetadata.schema.type.PersonaContext;
import org.openmetadata.schema.type.PersonaContextDefinition;
import org.openmetadata.schema.type.aicontext.AssetContext;
import org.openmetadata.schema.type.aicontext.FieldContext;
import org.openmetadata.schema.type.aicontext.KnowledgeItem;
import org.openmetadata.schema.type.aicontext.Observability;
import org.openmetadata.schema.type.aicontext.TableContext;
import org.openmetadata.schema.type.personaContext.ContextRule;
import org.openmetadata.schema.type.personaContext.ContextSection;
import org.openmetadata.schema.type.personaContext.SearchScope;
import org.openmetadata.schema.type.personaContext.SharedKnowledge;

class PersonaContextMarkdownTest {

  @Test
  void searchScopeDescribesARelevanceDefault() {
    Persona persona = persona();
    PersonaContext context =
        new PersonaContext()
            .withPersona(persona.getEntityReference())
            .withGeneratedAt(1782864000000L)
            .withSearchScope(new SearchScope().withEntityTypes(Set.of("table")))
            .withSharedKnowledge(new SharedKnowledge());

    String markdown =
        PersonaContextMarkdown.render(
                persona,
                new PersonaContextDefinition().withCharacterBudget(50_000),
                List.of(),
                context,
                false)
            .markdown();

    assertTrue(markdown.contains("Search tools are asked to apply this scope by default"));
    assertTrue(markdown.contains("results may be narrowed"));
    assertTrue(markdown.contains("not a permission boundary"));
    assertTrue(markdown.contains("tool may search outside it"));
    assertFalse(markdown.contains("will not appear in results"));
  }

  @Test
  void renderReservesFullKnowledgeBeforeAssetsEvenWhenKnowledgeExceedsTheBudget() {
    String fullArticle = "A".repeat(3000);
    Persona persona = persona();
    PersonaContextDefinition definition =
        new PersonaContextDefinition().withCharacterBudget(300).withRules(List.of(rule()));
    PersonaContext context =
        new PersonaContext()
            .withPersona(persona.getEntityReference())
            .withGeneratedAt(1782864000000L)
            .withSharedKnowledge(
                new SharedKnowledge()
                    .withArticles(
                        List.of(
                            new KnowledgeItem()
                                .withType(KnowledgeItem.Type.PAGE)
                                .withName("Revenue Rules")
                                .withFullyQualifiedName("kb.revenue")
                                .withContent(fullArticle))));

    PersonaContextBuilder.MaterializedPersonaContext result =
        PersonaContextMarkdown.render(
            persona, definition, List.of(materializedRule()), context, false);

    assertTrue(result.markdown().contains(fullArticle));
    assertTrue(result.markdown().length() > 300);
    assertTrue(Boolean.TRUE.equals(result.context().getTruncated()));
    assertEquals(1, result.context().getManifest().size());
  }

  @Test
  void anArticleARuleSelectsKeepsItsRulesAndItsSqlAsWritten() {
    Page article =
        new Page()
            .withName("refunds")
            .withDescription(
                "<div data-type=\"rule\" data-level=\"never\">Filter by a &lt;b AND c&gt; 0.</div>");
    KnowledgeItem item = new KnowledgeItem().withType(KnowledgeItem.Type.PAGE).withName("refunds");
    ContextRule articleRule = rule().withEntityType("page").withFullyRendered(true);
    Persona persona = persona();

    String markdown =
        PersonaContextMarkdown.render(
                persona,
                new PersonaContextDefinition()
                    .withCharacterBudget(50_000)
                    .withRules(List.of(articleRule)),
                List.of(
                    new PersonaContextBuilder.RuleMaterialization(
                        articleRule,
                        1,
                        List.of(
                            new PersonaContextBuilder.SelectedEntity(
                                "33333333-3333-3333-3333-333333333333",
                                Map.of(),
                                new AIContext()
                                    .withEntityType("page")
                                    .withFullyQualifiedName("refunds"),
                                item,
                                article,
                                List.of())))),
                new PersonaContext()
                    .withPersona(persona.getEntityReference())
                    .withGeneratedAt(1782864000000L)
                    .withSharedKnowledge(new SharedKnowledge()),
                false)
            .markdown();

    assertTrue(
        markdown.contains(":::rule{level=\"never\"}\nFilter by a <b AND c> 0.\n:::"), markdown);
  }

  @Test
  void anInlineImageInAnArticleDoesNotStarveTheAssetRulesOfBudget() {
    // Reproduces divisionsinc: one article carried a base64 architecture diagram that was larger
    // than the whole character budget, so every asset rule fell through to the manifest.
    String article =
        "<p>The semantic layer unifies definitions.</p>"
            + "<p><img src=\"data:image/png;base64,"
            + "A".repeat(20_000)
            + "\"></p>";
    Persona persona = persona();
    ContextRule assetRule = rule();
    PersonaContextDefinition definition =
        new PersonaContextDefinition().withCharacterBudget(4_000).withRules(List.of(assetRule));
    PersonaContext context =
        new PersonaContext()
            .withPersona(persona.getEntityReference())
            .withGeneratedAt(1782864000000L)
            .withSharedKnowledge(
                new SharedKnowledge()
                    .withArticles(
                        List.of(
                            new KnowledgeItem()
                                .withType(KnowledgeItem.Type.PAGE)
                                .withName("Semantic Layer")
                                .withFullyQualifiedName("kb.semantic-layer")
                                .withContent(article))));

    PersonaContextBuilder.MaterializedPersonaContext result =
        PersonaContextMarkdown.render(
            persona,
            definition,
            List.of(
                new PersonaContextBuilder.RuleMaterialization(
                    assetRule, 1, List.of(selectedEntity()))),
            context,
            false);

    assertFalse(result.markdown().contains("base64"));
    assertTrue(result.markdown().contains("The semantic layer unifies definitions."));
    // The budget the image was consuming now reaches the asset rule, which renders in full.
    assertTrue(result.markdown().contains("### Schema"));
    assertEquals(1, result.context().getRules().getFirst().getRenderedFull());
    assertTrue(result.context().getManifest().isEmpty());
    assertFalse(Boolean.TRUE.equals(result.context().getTruncated()));
  }

  @Test
  void knowledgeRulesAreAlwaysFullyRendered() {
    Persona persona = persona();
    ContextRule selectedRule =
        new ContextRule()
            .withName("Revenue metrics")
            .withEntityType("metric")
            .withSections(Set.of(ContextSection.DEFINITION))
            .withFullyRendered(false);
    Metric metric =
        new Metric()
            .withName("revenue")
            .withFullyQualifiedName("metrics.revenue")
            .withDescription("Recognized revenue after adjustments.")
            .withMetricExpression(new MetricExpression().withCode("SUM(order_total)"));
    KnowledgeItem item =
        new KnowledgeItem()
            .withType(KnowledgeItem.Type.METRIC)
            .withName("revenue")
            .withFullyQualifiedName("metrics.revenue")
            .withContent("Recognized revenue after adjustments.\nSUM(order_total)");
    AIContext aiContext =
        new AIContext()
            .withEntityType("metric")
            .withFullyQualifiedName("metrics.revenue")
            .withDisplayName("Revenue");
    PersonaContextBuilder.SelectedEntity selected =
        new PersonaContextBuilder.SelectedEntity(
            "33333333-3333-3333-3333-333333333333", Map.of(), aiContext, item, metric, List.of());
    PersonaContextDefinition definition =
        new PersonaContextDefinition().withCharacterBudget(50_000).withRules(List.of(selectedRule));
    PersonaContext context =
        new PersonaContext()
            .withPersona(persona.getEntityReference())
            .withGeneratedAt(1782864000000L)
            .withSharedKnowledge(new SharedKnowledge());

    String selectedMarkdown =
        PersonaContextMarkdown.render(
                persona,
                definition,
                List.of(
                    new PersonaContextBuilder.RuleMaterialization(
                        selectedRule, 1, List.of(selected))),
                context,
                false)
            .markdown();

    assertTrue(selectedMarkdown.contains("### Definition"));
    assertTrue(selectedMarkdown.contains("SUM(order_total)"));

    selectedRule.setFullyRendered(true);
    String fullMarkdown =
        PersonaContextMarkdown.render(
                persona,
                definition,
                List.of(
                    new PersonaContextBuilder.RuleMaterialization(
                        selectedRule, 1, List.of(selected))),
                new PersonaContext()
                    .withPersona(persona.getEntityReference())
                    .withGeneratedAt(1782864000000L)
                    .withSharedKnowledge(new SharedKnowledge()),
                false)
            .markdown();

    assertTrue(fullMarkdown.contains("SUM(order_total)"));
  }

  @Test
  void renderHonorsSelectedAssetSections() {
    Persona persona = persona();
    ContextRule selectedRule =
        rule().withSections(Set.of(ContextSection.DESCRIPTION, ContextSection.SCHEMA));
    PersonaContextDefinition definition =
        new PersonaContextDefinition().withCharacterBudget(50_000).withRules(List.of(selectedRule));
    PersonaContext context =
        new PersonaContext()
            .withPersona(persona.getEntityReference())
            .withGeneratedAt(1782864000000L)
            .withSharedKnowledge(new SharedKnowledge());
    PersonaContextBuilder.RuleMaterialization materialization =
        new PersonaContextBuilder.RuleMaterialization(selectedRule, 1, List.of(selectedEntity()));

    String markdown =
        PersonaContextMarkdown.render(persona, definition, List.of(materialization), context, false)
            .markdown();

    assertTrue(markdown.contains("### Schema"));
    assertFalse(markdown.contains("Frequent Joins"));
    assertFalse(markdown.contains("Data Profile"));
  }

  @Test
  void fullyRenderedAssetRulesIgnoreSectionSelection() {
    Persona persona = persona();
    ContextRule selectedRule =
        rule().withSections(Set.of(ContextSection.DESCRIPTION)).withFullyRendered(true);
    PersonaContext context =
        new PersonaContext()
            .withPersona(persona.getEntityReference())
            .withGeneratedAt(1782864000000L)
            .withSharedKnowledge(new SharedKnowledge());

    String markdown =
        PersonaContextMarkdown.render(
                persona,
                new PersonaContextDefinition()
                    .withCharacterBudget(50_000)
                    .withRules(List.of(selectedRule)),
                List.of(
                    new PersonaContextBuilder.RuleMaterialization(
                        selectedRule, 1, List.of(selectedEntity()))),
                context,
                false)
            .markdown();

    assertTrue(markdown.contains("### Schema"));
  }

  @Test
  void definitionHashIsStableForEquivalentDefinitions() {
    PersonaContextDefinition first =
        new PersonaContextDefinition().withRules(List.of(rule())).withCharacterBudget(400_000);
    PersonaContextDefinition second =
        new PersonaContextDefinition().withRules(List.of(rule())).withCharacterBudget(400_000);

    assertEquals(
        PersonaContextHash.definitionHash(first), PersonaContextHash.definitionHash(second));
  }

  @Test
  void contentFingerprintDoesNotChangeOnlyBecauseGeneratedAtChanges() {
    Persona persona = persona();
    PersonaContextDefinition definition =
        new PersonaContextDefinition().withRules(List.of(rule())).withCharacterBudget(50_000);

    PersonaContextBuilder.MaterializedPersonaContext first =
        PersonaContextMarkdown.render(
            persona,
            definition,
            List.of(materializedRule()),
            new PersonaContext()
                .withPersona(persona.getEntityReference())
                .withGeneratedAt(1_000L)
                .withSharedKnowledge(new SharedKnowledge()),
            false);
    PersonaContextBuilder.MaterializedPersonaContext second =
        PersonaContextMarkdown.render(
            persona,
            definition,
            List.of(materializedRule()),
            new PersonaContext()
                .withPersona(persona.getEntityReference())
                .withGeneratedAt(2_000L)
                .withSharedKnowledge(new SharedKnowledge()),
            false);

    assertEquals(first.context().getFingerprint(), second.context().getFingerprint());
    assertFalse(first.markdown().equals(second.markdown()));
  }

  @Test
  void manifestPointersUseTheAssetContextTool() {
    Persona persona = persona();
    PersonaContextBuilder.MaterializedPersonaContext result =
        PersonaContextMarkdown.render(
            persona,
            new PersonaContextDefinition().withCharacterBudget(300).withRules(List.of(rule())),
            List.of(materializedRule()),
            new PersonaContext()
                .withPersona(persona.getEntityReference())
                .withGeneratedAt(1782864000000L)
                .withSharedKnowledge(new SharedKnowledge()),
            false);

    assertTrue(result.markdown().contains("# Overflow Manifest"));
    assertTrue(
        result
            .markdown()
            .contains(
                "fetch get_asset_context(entityType=`table`, "
                    + "fqn=`ecommerce.public.semantic.fact_orders`)"));
    assertFalse(result.markdown().contains("GET /v1/"));
  }

  @Test
  void renderIncludesBatchedProfileSummaryAndCallerSensitivePointer() {
    Persona persona = persona();
    ContextRule selectedRule =
        rule().withSections(Set.of(ContextSection.DESCRIPTION, ContextSection.PROFILE));
    PersonaContextDefinition definition =
        new PersonaContextDefinition().withCharacterBudget(50_000).withRules(List.of(selectedRule));
    PersonaContext context =
        new PersonaContext()
            .withPersona(persona.getEntityReference())
            .withGeneratedAt(1782864000000L)
            .withSharedKnowledge(new SharedKnowledge());
    PersonaContextBuilder.SelectedEntity selected = selectedEntity();
    selected
        .context()
        .withObservability(new Observability().withRowCount(42.0).withProfiledAt(1782864000000L));

    String markdown =
        PersonaContextMarkdown.render(
                persona,
                definition,
                List.of(
                    new PersonaContextBuilder.RuleMaterialization(
                        selectedRule, 1, List.of(selected))),
                context,
                false)
            .markdown();

    assertTrue(markdown.contains("**Row count:** 42"));
    assertTrue(markdown.contains("**Profiled at:** 2026-07-01T"));
    assertTrue(markdown.contains("Column-level profile details are caller-sensitive"));
    assertTrue(
        markdown.contains(
            "fetch get_asset_context(entityType=`table`, "
                + "fqn=`ecommerce.public.semantic.fact_orders`) "
                + "for the latest permitted profile"));
    assertFalse(markdown.contains("GET /v1/"));
    assertEquals(1, markdown.split("### Data Profile", -1).length - 1);
  }

  @Test
  void compactTierUsesTheAssetContextTool() {
    Persona persona = persona();
    ContextRule selectedRule = rule();
    PersonaContextBuilder.SelectedEntity selected = selectedEntity();
    selected.context().withDescription("A".repeat(3000));
    PersonaContextBuilder.MaterializedPersonaContext result =
        PersonaContextMarkdown.render(
            persona,
            new PersonaContextDefinition()
                .withCharacterBudget(2400)
                .withRules(List.of(selectedRule)),
            List.of(
                new PersonaContextBuilder.RuleMaterialization(selectedRule, 1, List.of(selected))),
            new PersonaContext()
                .withPersona(persona.getEntityReference())
                .withGeneratedAt(1782864000000L)
                .withSharedKnowledge(new SharedKnowledge()),
            false);

    assertEquals(1, result.context().getRules().getFirst().getRenderedCompact());
    assertTrue(
        result
            .markdown()
            .contains(
                "_Compact rendering — fetch get_asset_context(entityType=`table`, "
                    + "fqn=`ecommerce.public.semantic.fact_orders`) "
                    + "for the complete asset context._"));
    assertFalse(result.markdown().contains("GET /v1/"));
  }

  @Test
  void contextToolCallSanitizesDelimiterSensitiveArguments() {
    assertEquals(
        "get_asset_context(entityType=`table variant`, fqn=`svc.db.orders current`)",
        PersonaContextMarkdown.contextToolCall("ta`ble\nvariant", "svc.db.or`ders\r\ncurrent"));
  }

  private static Persona persona() {
    return new Persona()
        .withId(UUID.fromString("11111111-1111-1111-1111-111111111111"))
        .withName("businessAnalyst")
        .withFullyQualifiedName("businessAnalyst")
        .withDisplayName("Business Analyst");
  }

  private static ContextRule rule() {
    return new ContextRule()
        .withName("Semantic tables")
        .withEntityType("table")
        .withMaxAssets(200)
        .withSections(Set.of(ContextSection.DESCRIPTION, ContextSection.SCHEMA));
  }

  private static PersonaContextBuilder.RuleMaterialization materializedRule() {
    return new PersonaContextBuilder.RuleMaterialization(rule(), 1, List.of(selectedEntity()));
  }

  private static PersonaContextBuilder.SelectedEntity selectedEntity() {
    AIContext context =
        new AIContext()
            .withEntityType("table")
            .withFullyQualifiedName("ecommerce.public.semantic.fact_orders")
            .withDisplayName("Fact Orders")
            .withDescription("One row per order.")
            .withAssetContext(
                new AssetContext()
                    .withTable(
                        new TableContext()
                            .withColumns(
                                List.of(
                                    new FieldContext()
                                        .withName("order_id")
                                        .withDataType("BIGINT")))));
    return new PersonaContextBuilder.SelectedEntity(
        "22222222-2222-2222-2222-222222222222", Map.of(), context, null, null, List.of());
  }
}
