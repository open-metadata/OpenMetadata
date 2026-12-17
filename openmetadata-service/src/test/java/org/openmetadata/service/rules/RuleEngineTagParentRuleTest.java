package org.openmetadata.service.rules;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.jamsesso.jsonlogic.JsonLogic;
import io.github.jamsesso.jsonlogic.JsonLogicException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openmetadata.schema.entity.data.Table;
import org.openmetadata.schema.type.TagLabel;
import org.openmetadata.schema.type.TagLabel.TagSource;
import org.openmetadata.schema.utils.JsonUtils;

/** Rules as the query builder saves "Tags → Has parent", alone or with a "Source" row. */
class RuleEngineTagParentRuleTest {

  private static String hasParent(String... parents) {
    return "{\"hasParent\":[{\"var\":\"tagFQN\"},%s]}"
        .formatted(JsonUtils.pojoToJson(List.of(parents)));
  }

  private static String anyTag(String condition) {
    return "{\"some\":[{\"var\":\"tags\"},%s]}".formatted(condition);
  }

  private static String anyTagFrom(TagSource source, String... parents) {
    return anyTag(
        "{\"and\":[{\"==\":[{\"var\":\"source\"},\"%s\"]},%s]}"
            .formatted(source.value(), hasParent(parents)));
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

  private static Map<String, Object> tableWith(TagLabel... tags) {
    Table table = new Table().withId(UUID.randomUUID()).withName("orders").withTags(List.of(tags));
    return JsonUtils.getMap(table);
  }

  private static Object apply(String rule, TagLabel... tags) {
    return RuleEngine.getInstance().apply(rule, tableWith(tags));
  }

  @Test
  void matchesATagOfTheClassification() {
    String rule = anyTag(hasParent("PII"));

    assertEquals(true, apply(rule, classificationTag("PII.Sensitive")));
    assertEquals(true, apply(rule, classificationTag("Tier.Tier1"), classificationTag("PII.None")));
  }

  @Test
  void doesNotMatchTagsOfAnotherClassification() {
    assertEquals(
        false, apply(anyTag(hasParent("PII")), classificationTag("PersonalData.Personal")));
  }

  @Test
  void doesNotMatchAnEntityWithoutTags() {
    assertEquals(false, apply(anyTag(hasParent("PII"))));
  }

  @Test
  void matchesWhenAnyOfSeveralParentsIsPresent() {
    String rule = anyTag(hasParent("PII", "Tier"));

    assertEquals(true, apply(rule, classificationTag("Tier.Tier1")));
    assertEquals(false, apply(rule, classificationTag("PersonalData.Personal")));
  }

  @Test
  void comparesWholeSegmentsNotTextPrefixes() {
    String rule = anyTag(hasParent("PII"));

    assertEquals(false, apply(rule, classificationTag("PIIx.Sensitive")));
    assertEquals(false, apply(rule, classificationTag("\"PII.v2\".Email")));
  }

  @Test
  void aTagIsNotItsOwnParent() {
    assertEquals(
        false, apply(anyTag(hasParent("Business.Revenue")), glossaryTerm("Business.Revenue")));
  }

  @Test
  void matchesQuotedDottedNames() {
    TagLabel email = classificationTag("\"pii.v2\".\"email.address\"");

    assertEquals(true, apply(anyTag(hasParent("\"pii.v2\"")), email));
    assertEquals(false, apply(anyTag(hasParent("pii")), email));
  }

  @Test
  void matchesNestedGlossaryTermsAtAnyDepth() {
    TagLabel revenue = glossaryTerm("Business.Finance.Revenue");

    assertEquals(true, apply(anyTag(hasParent("Business")), revenue));
    assertEquals(true, apply(anyTag(hasParent("Business.Finance")), revenue));
    assertEquals(false, apply(anyTag(hasParent("Business.Sales")), revenue));
  }

  @Test
  void sourceTellsAClassificationFromAGlossaryOfTheSameName() {
    TagLabel classified = classificationTag("PII.Sensitive");
    TagLabel term = glossaryTerm("PII.Customer");

    assertEquals(true, apply(anyTagFrom(TagSource.CLASSIFICATION, "PII"), classified));
    assertEquals(false, apply(anyTagFrom(TagSource.GLOSSARY, "PII"), classified));
    assertEquals(true, apply(anyTagFrom(TagSource.GLOSSARY, "PII"), term));
    assertEquals(false, apply(anyTagFrom(TagSource.CLASSIFICATION, "PII"), term));
  }

  @Test
  void negatedRuleMatchesOnlyWhenNoTagHasTheParent() {
    String noneUnderPii = "{\"!\":%s}".formatted(anyTag(hasParent("PII")));

    assertEquals(true, apply(noneUnderPii, classificationTag("Tier.Tier1")));
    assertEquals(true, apply(noneUnderPii));
    assertEquals(false, apply(noneUnderPii, classificationTag("PII.Sensitive")));
  }

  /**
   * Evaluates without {@link RuleEngine#apply}, which turns every exception into {@code false}:
   * rule validation calls the operator directly, so a throwing operator would fail entity writes.
   */
  private static Object applyUnguarded(String rule, TagLabel... tags) throws JsonLogicException {
    JsonLogic jsonLogic = new JsonLogic();
    LogicOps.addCustomOps(jsonLogic);
    return jsonLogic.apply(rule, tableWith(tags));
  }

  @Test
  void malformedOrMissingArgumentsDoNotMatch() throws JsonLogicException {
    TagLabel sensitive = classificationTag("PII.Sensitive");

    assertEquals(false, applyUnguarded(anyTag(hasParent("\"PII")), sensitive));
    assertEquals(false, applyUnguarded(anyTag(hasParent()), sensitive));
    assertEquals(
        false, applyUnguarded(anyTag("{\"hasParent\":[{\"var\":\"tagFQN\"}]}"), sensitive));
    assertEquals(
        false, applyUnguarded(anyTag("{\"hasParent\":[{\"var\":\"tagFQN\"},\"PII\"]}"), sensitive));
    assertEquals(
        false,
        applyUnguarded(anyTag("{\"hasParent\":[{\"var\":\"missing\"},[\"PII\"]]}"), sensitive));
  }

  @Test
  void isListedForTheUi() {
    assertTrue(LogicOps.getCustomOpsKeys().contains("hasParent"));
  }
}
