package org.openmetadata.service.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TagLabel.TagSource;
import org.openmetadata.schema.utils.JsonUtils;

/**
 * Evaluates the plain JSON Logic the workflow builder saves for "Classification Any in X" and
 * "Glossary Any in X" (utils/queryBuilder/jsonLogicTagParentVar.ts) against the raw
 * serialized entity, the context {@link RuleEngine#apply(String, Map)} receives from {@code
 * CheckEntityAttributesImpl} and {@code TriggerEntityFilter}. No custom operation is involved: the
 * shape must hold on stock json-logic-java.
 */
class RuleEngineTagParentRuleTest {

  private static String prefixCondition(String parent) {
    String prefix = "%s.".formatted(parent);
    return "{\"==\":[{\"substr\":[{\"var\":\"tagFQN\"},0,%d]},%s]}"
        .formatted(prefix.length(), JsonUtils.pojoToJson(prefix));
  }

  private static String fromParents(TagSource source, String... parents) {
    String anyPrefix =
        Arrays.stream(parents)
            .map(RuleEngineTagParentRuleTest::prefixCondition)
            .collect(Collectors.joining(","));
    return "{\"some\":[{\"var\":\"tags\"},{\"and\":[{\"==\":[{\"var\":\"source\"},\"%s\"]},{\"or\":[%s]}]}]}"
        .formatted(source.value(), anyPrefix);
  }

  private static String notFromParents(TagSource source, String... parents) {
    return "{\"!\":%s}".formatted(fromParents(source, parents));
  }

  private static TagLabel tag(String tagFqn, TagSource source) {
    return new TagLabel()
        .withTagFQN(tagFqn)
        .withSource(source)
        .withLabelType(TagLabel.LabelType.MANUAL)
        .withState(TagLabel.State.CONFIRMED);
  }

  private static TagLabel classificationTag(String tagFqn) {
    return tag(tagFqn, TagSource.CLASSIFICATION);
  }

  private static TagLabel glossaryTerm(String termFqn) {
    return tag(termFqn, TagSource.GLOSSARY);
  }

  private static Object apply(String rule, TagLabel... tags) {
    Table table = new Table().withId(UUID.randomUUID()).withName("orders").withTags(List.of(tags));
    return RuleEngine.getInstance().apply(rule, JsonUtils.getMap(table));
  }

  @Test
  void matchesAnyTagOfTheClassification() {
    String rule = fromParents(TagSource.CLASSIFICATION, "PII");

    assertEquals(true, apply(rule, classificationTag("PII.Sensitive")));
    assertEquals(true, apply(rule, classificationTag("Tier.Tier1"), classificationTag("PII.None")));
  }

  @Test
  void doesNotMatchTagsOfAnotherClassification() {
    assertEquals(
        false,
        apply(
            fromParents(TagSource.CLASSIFICATION, "PII"),
            classificationTag("PersonalData.Personal")));
  }

  @Test
  void doesNotMatchAnEntityWithoutTags() {
    assertEquals(false, apply(fromParents(TagSource.CLASSIFICATION, "PII")));
  }

  @Test
  void matchesWhenAnyOfSeveralParentsIsPresent() {
    String rule = fromParents(TagSource.CLASSIFICATION, "PII", "Tier");

    assertEquals(true, apply(rule, classificationTag("Tier.Tier1")));
    assertEquals(false, apply(rule, classificationTag("PersonalData.SpecialCategory")));
  }

  @Test
  void keepsAClassificationAndAGlossaryOfTheSameNameApart() {
    String classificationRule = fromParents(TagSource.CLASSIFICATION, "PII");
    String glossaryRule = fromParents(TagSource.GLOSSARY, "PII");

    assertEquals(false, apply(classificationRule, glossaryTerm("PII.Customer")));
    assertEquals(true, apply(glossaryRule, glossaryTerm("PII.Customer")));
    assertEquals(false, apply(glossaryRule, classificationTag("PII.Sensitive")));
  }

  @Test
  void matchesNestedTagsAndTerms() {
    assertEquals(
        true,
        apply(
            fromParents(TagSource.CLASSIFICATION, "PII"),
            classificationTag("PII.Sensitive.Email")));
    assertEquals(
        true,
        apply(
            fromParents(TagSource.GLOSSARY, "Business"),
            glossaryTerm("Business.Customer.Address")));
  }

  @Test
  void doesNotMatchAParentThatOnlySharesANamePrefix() {
    assertEquals(
        false,
        apply(
            fromParents(TagSource.CLASSIFICATION, "PII"),
            classificationTag("PIIExtended.Sensitive")));
  }

  @Test
  void doesNotFailOnATagShorterThanThePrefix() {
    assertEquals(
        false,
        apply(
            fromParents(TagSource.CLASSIFICATION, "LongClassificationName"),
            classificationTag("A.B")));
  }

  @Test
  void matchesQuotedDottedAndNonAsciiNames() {
    assertEquals(
        true,
        apply(
            fromParents(TagSource.CLASSIFICATION, "\"pii.v2\""),
            classificationTag("\"pii.v2\".Sensitive")));
    assertEquals(
        false,
        apply(
            fromParents(TagSource.CLASSIFICATION, "pii"),
            classificationTag("\"pii.v2\".Sensitive")));
    assertEquals(true, apply(fromParents(TagSource.GLOSSARY, "个人信息"), glossaryTerm("个人信息.邮箱")));
  }

  /** FQNs as the server builds them for dotted names: each dotted segment is wrapped in quotes. */
  @Test
  void matchesDottedTagsAndTermsUnderQuotedParents() {
    String dottedClassification = fromParents(TagSource.CLASSIFICATION, "\"pii.v2\"");
    String dottedGlossary = fromParents(TagSource.GLOSSARY, "\"biz.gl\"");

    assertEquals(
        true, apply(dottedClassification, classificationTag("\"pii.v2\".\"a.b\".\"c.d\"")));
    assertEquals(true, apply(dottedGlossary, glossaryTerm("\"biz.gl\".\"x.y\".\"c.d\"")));
    assertEquals(false, apply(dottedGlossary, classificationTag("\"biz.gl\".\"x.y\"")));
    assertEquals(
        true,
        apply(fromParents(TagSource.CLASSIFICATION, "PII"), classificationTag("PII.\"a.b\"")));
  }

  @Test
  void doesNotConfuseAPlainParentWithADottedOneStartingWithItsName() {
    assertEquals(
        false,
        apply(fromParents(TagSource.CLASSIFICATION, "PII"), classificationTag("\"PII.x\".t")));
    assertEquals(
        false,
        apply(
            fromParents(TagSource.CLASSIFICATION, "\"PII.x\""),
            classificationTag("PII.Sensitive")));
  }

  @Test
  void negatedRuleMatchesOnlyWhenNoTagOfTheParentsIsPresent() {
    String rule = notFromParents(TagSource.CLASSIFICATION, "PII", "PersonalData");

    assertEquals(false, apply(rule, classificationTag("PII.Sensitive")));
    assertEquals(false, apply(rule, classificationTag("PersonalData.Personal")));
    assertEquals(true, apply(rule, classificationTag("Tier.Tier1")));
    assertEquals(true, apply(rule, glossaryTerm("PII.Customer")));
    assertEquals(true, apply(rule));
  }
}
